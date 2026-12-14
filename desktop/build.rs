use std::path::Path;

fn main() {
    let config = slint_build::CompilerConfiguration::new().with_style("fluent".into());
    slint_build::compile_with_config("ui/main.slint", config).unwrap();

    // The program's icon in Windows (Explorer, taskbar, installer, tray) is the one the Android
    // app uses. It is stored in the exe as a resource, which only the MSVC linker takes as a .res file.
    println!("cargo:rerun-if-changed=icon/icon.ico");
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("windows") && std::env::var("CARGO_CFG_TARGET_ENV").as_deref() == Ok("msvc") {
        let ico = std::fs::read("icon/icon.ico").unwrap();
        let out = Path::new(&std::env::var("OUT_DIR").unwrap()).join("icon.res");
        std::fs::write(&out, icon_resources(&ico)).unwrap();
        println!("cargo:rustc-link-arg-bins={}", out.display());
    }
}

/// The contents of a `.res` file that holds the icons of an `.ico` file as icon group number 1,
/// which is what Windows shows for the exe. Layout: https://learn.microsoft.com/windows/win32/menurc/resource-file-formats
fn icon_resources(ico: &[u8]) -> Vec<u8> {
    const RT_ICON: u16 = 3;
    const RT_GROUP_ICON: u16 = 14;
    let u16_at = |i: usize| u16::from_le_bytes([ico[i], ico[i + 1]]);
    let u32_at = |i: usize| u32::from_le_bytes([ico[i], ico[i + 1], ico[i + 2], ico[i + 3]]);

    let mut res = Vec::new();
    // One resource: sizes, type and name as numbers, then the data, each part padded to 4 bytes.
    let mut add = |kind: u16, name: u16, data: &[u8]| {
        res.extend((data.len() as u32).to_le_bytes());
        res.extend(32u32.to_le_bytes()); // size of this header
        res.extend([0xFF, 0xFF]);
        res.extend(kind.to_le_bytes());
        res.extend([0xFF, 0xFF]);
        res.extend(name.to_le_bytes());
        res.extend(0u32.to_le_bytes()); // data version
        res.extend(0x1030u16.to_le_bytes()); // memory flags: moveable, pure, discardable
        res.extend(0u16.to_le_bytes()); // language: neutral
        res.extend(0u32.to_le_bytes()); // version
        res.extend(0u32.to_le_bytes()); // characteristics
        res.extend(data);
        res.resize(res.len().next_multiple_of(4), 0);
    };
    add(0, 0, &[]); // a .res file starts with one empty resource

    assert!(u16_at(0) == 0 && u16_at(2) == 1, "icon/icon.ico is not an icon file");
    let count = u16_at(4) as usize;
    let mut group = Vec::new();
    group.extend([0, 0, 1, 0]);
    group.extend((count as u16).to_le_bytes());
    for n in 0..count {
        let entry = 6 + n * 16; // width, height, colours, reserved, planes, bits, size, offset
        let (size, offset) = (u32_at(entry + 8) as usize, u32_at(entry + 12) as usize);
        add(RT_ICON, n as u16 + 1, &ico[offset..offset + size]);
        group.extend(&ico[entry..entry + 12]);
        group.extend((n as u16 + 1).to_le_bytes()); // the group refers to the icon by number, not offset
    }
    add(RT_GROUP_ICON, 1, &group);
    res
}
