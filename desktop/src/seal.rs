pub const NONCE_BYTES: usize = 12;
const TAG_BYTES: usize = 16;

pub fn seal(key: &str, aad: &[u8], plain: &[u8]) -> Option<Vec<u8>> {
    let mut nonce = [0u8; NONCE_BYTES];
    crate::pairing::fill_random(&mut nonce).ok()?;
    seal_with(&key_bytes(key)?, &nonce, aad, plain)
}

fn seal_with(key: &[u8; 16], nonce: &[u8; NONCE_BYTES], aad: &[u8], plain: &[u8]) -> Option<Vec<u8>> {
    let mut data = plain.to_vec();
    let mut tag = [0u8; TAG_BYTES];
    backend::gcm(true, key, nonce, aad, &mut data, &mut tag).then(|| [&nonce[..], &data, &tag].concat())
}

pub fn open(key: &str, aad: &[u8], sealed: &[u8]) -> Option<Vec<u8>> {
    if sealed.len() < NONCE_BYTES + TAG_BYTES {
        return None;
    }
    let (nonce, rest) = sealed.split_at(NONCE_BYTES);
    let (body, tag) = rest.split_at(rest.len() - TAG_BYTES);
    let mut data = body.to_vec();
    let mut tag: [u8; TAG_BYTES] = tag.try_into().ok()?;
    backend::gcm(false, &key_bytes(key)?, nonce.try_into().ok()?, aad, &mut data, &mut tag).then_some(data)
}

pub fn topic_id(key: &str) -> Option<String> {
    let digest = backend::sha256(format!("phonesync relay topic {key}").as_bytes())?;
    Some(digest[..16].iter().map(|b| format!("{b:02x}")).collect())
}

fn key_bytes(key: &str) -> Option<[u8; 16]> {
    if key.len() != 32 || !key.bytes().all(|b| b.is_ascii_hexdigit()) {
        return None;
    }
    let mut out = [0u8; 16];
    for (i, byte) in out.iter_mut().enumerate() {
        *byte = u8::from_str_radix(&key[2 * i..2 * i + 2], 16).ok()?;
    }
    Some(out)
}

#[cfg(windows)]
mod backend {
    use std::ffi::c_void;
    use std::ptr::{null, null_mut};

    #[repr(C)]
    struct AuthInfo {
        size: u32,
        version: u32,
        nonce: *const u8,
        nonce_len: u32,
        aad: *const u8,
        aad_len: u32,
        tag: *mut u8,
        tag_len: u32,
        mac_context: *mut u8,
        mac_context_len: u32,
        aad_total: u32,
        data_total: u64,
        flags: u32,
    }

    const SHA256_ALGORITHM: usize = 0x41;

    pub fn sha256(data: &[u8]) -> Option<[u8; 32]> {
        #[link(name = "bcrypt")]
        extern "system" {
            fn BCryptHash(algorithm: usize, secret: *const u8, secret_len: u32, input: *const u8, input_len: u32, output: *mut u8, output_len: u32) -> i32;
        }
        let mut out = [0u8; 32];
        let status = unsafe { BCryptHash(SHA256_ALGORITHM, null(), 0, data.as_ptr(), data.len() as u32, out.as_mut_ptr(), out.len() as u32) };
        (status == 0).then_some(out)
    }

    type Operation = unsafe extern "system" fn(*mut c_void, *const u8, u32, *const AuthInfo, *mut u8, u32, *mut u8, u32, *mut u32, u32) -> i32;

    #[link(name = "bcrypt")]
    extern "system" {
        fn BCryptOpenAlgorithmProvider(algorithm: *mut *mut c_void, id: *const u16, implementation: *const u16, flags: u32) -> i32;
        fn BCryptSetProperty(object: *mut c_void, property: *const u16, input: *const u8, length: u32, flags: u32) -> i32;
        fn BCryptGenerateSymmetricKey(algorithm: *mut c_void, key: *mut *mut c_void, object: *mut u8, object_len: u32, secret: *const u8, secret_len: u32, flags: u32) -> i32;
        fn BCryptEncrypt(key: *mut c_void, input: *const u8, input_len: u32, info: *const AuthInfo, iv: *mut u8, iv_len: u32, output: *mut u8, output_len: u32, written: *mut u32, flags: u32) -> i32;
        fn BCryptDecrypt(key: *mut c_void, input: *const u8, input_len: u32, info: *const AuthInfo, iv: *mut u8, iv_len: u32, output: *mut u8, output_len: u32, written: *mut u32, flags: u32) -> i32;
        fn BCryptDestroyKey(key: *mut c_void) -> i32;
        fn BCryptCloseAlgorithmProvider(algorithm: *mut c_void, flags: u32) -> i32;
    }

    fn wide(text: &str) -> Vec<u16> {
        text.encode_utf16().chain(std::iter::once(0)).collect()
    }

    pub fn gcm(encrypt: bool, key: &[u8; 16], nonce: &[u8; 12], aad: &[u8], data: &mut [u8], tag: &mut [u8; 16]) -> bool {
        let operation: Operation = if encrypt { BCryptEncrypt } else { BCryptDecrypt };
        let (aes, property, mode) = (wide("AES"), wide("ChainingMode"), wide("ChainingModeGCM"));
        let info = AuthInfo {
            size: std::mem::size_of::<AuthInfo>() as u32,
            version: 1,
            nonce: nonce.as_ptr(),
            nonce_len: nonce.len() as u32,
            aad: aad.as_ptr(),
            aad_len: aad.len() as u32,
            tag: tag.as_mut_ptr(),
            tag_len: tag.len() as u32,
            mac_context: null_mut(),
            mac_context_len: 0,
            aad_total: 0,
            data_total: 0,
            flags: 0,
        };
        unsafe {
            let mut algorithm = null_mut();
            if BCryptOpenAlgorithmProvider(&mut algorithm, aes.as_ptr(), null(), 0) != 0 {
                return false;
            }
            let mut handle = null_mut();
            let mut written = 0;
            let length = data.len() as u32;
            let buffer = data.as_mut_ptr();
            let ok = BCryptSetProperty(algorithm, property.as_ptr(), mode.as_ptr().cast(), (mode.len() * 2) as u32, 0) == 0
                && BCryptGenerateSymmetricKey(algorithm, &mut handle, null_mut(), 0, key.as_ptr(), key.len() as u32, 0) == 0
                && operation(handle, buffer, length, &info, null_mut(), 0, buffer, length, &mut written, 0) == 0
                && written == length;
            if !handle.is_null() {
                BCryptDestroyKey(handle);
            }
            BCryptCloseAlgorithmProvider(algorithm, 0);
            ok
        }
    }
}

#[cfg(not(windows))]
mod backend {
    use std::ffi::{c_int, c_void};
    use std::ptr::null_mut;

    const GET_TAG: c_int = 0x10;
    const SET_TAG: c_int = 0x11;

    #[link(name = "crypto")]
    extern "C" {
        fn EVP_CIPHER_CTX_new() -> *mut c_void;
        fn EVP_CIPHER_CTX_free(context: *mut c_void);
        fn EVP_aes_128_gcm() -> *const c_void;
        fn EVP_CipherInit_ex(context: *mut c_void, cipher: *const c_void, engine: *mut c_void, key: *const u8, iv: *const u8, encrypt: c_int) -> c_int;
        fn EVP_CipherUpdate(context: *mut c_void, output: *mut u8, written: *mut c_int, input: *const u8, length: c_int) -> c_int;
        fn EVP_CipherFinal_ex(context: *mut c_void, output: *mut u8, written: *mut c_int) -> c_int;
        fn EVP_CIPHER_CTX_ctrl(context: *mut c_void, command: c_int, argument: c_int, data: *mut c_void) -> c_int;
        fn SHA256(data: *const u8, length: usize, output: *mut u8) -> *mut u8;
    }

    pub fn sha256(data: &[u8]) -> Option<[u8; 32]> {
        let mut out = [0u8; 32];
        let done = unsafe { !SHA256(data.as_ptr(), data.len(), out.as_mut_ptr()).is_null() };
        done.then_some(out)
    }

    pub fn gcm(encrypt: bool, key: &[u8; 16], nonce: &[u8; 12], aad: &[u8], data: &mut [u8], tag: &mut [u8; 16]) -> bool {
        unsafe {
            let context = EVP_CIPHER_CTX_new();
            if context.is_null() {
                return false;
            }
            let mut written = 0;
            let buffer = data.as_mut_ptr();
            let tag_pointer = tag.as_mut_ptr().cast();
            let ok = EVP_CipherInit_ex(context, EVP_aes_128_gcm(), null_mut(), key.as_ptr(), nonce.as_ptr(), c_int::from(encrypt)) == 1
                && EVP_CipherUpdate(context, null_mut(), &mut written, aad.as_ptr(), aad.len() as c_int) == 1
                && EVP_CipherUpdate(context, buffer, &mut written, buffer, data.len() as c_int) == 1
                && (encrypt || EVP_CIPHER_CTX_ctrl(context, SET_TAG, 16, tag_pointer) == 1)
                && EVP_CipherFinal_ex(context, buffer.add(data.len()), &mut written) == 1
                && (!encrypt || EVP_CIPHER_CTX_ctrl(context, GET_TAG, 16, tag_pointer) == 1);
            EVP_CIPHER_CTX_free(context);
            ok
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const KEY: &str = "0123456789abcdef0123456789abcdef";
    const AAD: &[u8] = b"/events 1700000000000";
    const PLAIN: &str = "H\u{e9}llo from a test \u{1f44b}";
    const VECTOR: &str = "000102030405060708090a0b1f2a4517c18205829379f1e9a1fa37edc4e033ff7172a1c216ab82569ad1d848053ac9d583b085";

    fn hex(bytes: &[u8]) -> String {
        bytes.iter().map(|b| format!("{b:02x}")).collect()
    }

    #[test]
    fn matches_the_vector_the_phone_is_tested_with() {
        let nonce = std::array::from_fn(|i| i as u8);
        let sealed = seal_with(&key_bytes(KEY).unwrap(), &nonce, AAD, PLAIN.as_bytes()).unwrap();
        assert_eq!(hex(&sealed), VECTOR);
        assert_eq!(open(KEY, AAD, &sealed).unwrap(), PLAIN.as_bytes());
    }

    #[test]
    fn refuses_a_changed_message_key_or_context() {
        let sealed = seal(KEY, AAD, b"text").unwrap();
        let mut changed = sealed.clone();
        *changed.last_mut().unwrap() ^= 1;
        assert!(open(KEY, AAD, &changed).is_none());
        assert!(open(KEY, b"/clipboard 1700000000000", &sealed).is_none());
        assert!(open("ffffffffffffffffffffffffffffffff", AAD, &sealed).is_none());
        assert!(open(KEY, AAD, &sealed[..20]).is_none());
        assert!(open("", AAD, &sealed).is_none());
    }

    #[test]
    fn the_relay_topic_matches_the_phone_and_hides_the_key() {
        assert_eq!(topic_id(KEY).unwrap(), "1b236430f42d0200882a4c74f48c248d");
    }

    #[test]
    fn hides_the_text_and_never_repeats() {
        let (a, b) = (seal(KEY, AAD, b"secret words").unwrap(), seal(KEY, AAD, b"secret words").unwrap());
        assert_ne!(a, b);
        assert!(!a.windows(6).any(|w| w == b"secret"));
    }
}
