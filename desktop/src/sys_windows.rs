//! The parts that talk to Windows directly: the tray icon and its pop-up notifications, starting
//! with Windows, and the clipboard. Plain `extern` declarations of the system functions, no crate.

use std::ffi::c_void;
use std::sync::atomic::{AtomicIsize, AtomicU32, Ordering};
use std::sync::OnceLock;

/// What the user chose from the tray icon.
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum TrayAction {
    Open,
    Quit,
}

type Handle = isize;

#[repr(C)]
struct Point {
    x: i32,
    y: i32,
}

#[repr(C)]
struct Msg {
    hwnd: Handle,
    message: u32,
    wparam: usize,
    lparam: isize,
    time: u32,
    pt: Point,
    private: u32,
}

#[repr(C)]
struct WndClass {
    style: u32,
    proc: unsafe extern "system" fn(Handle, u32, usize, isize) -> isize,
    class_extra: i32,
    window_extra: i32,
    instance: Handle,
    icon: Handle,
    cursor: Handle,
    background: Handle,
    menu_name: *const u16,
    class_name: *const u16,
}

#[repr(C)]
struct Guid {
    a: u32,
    b: u16,
    c: u16,
    d: [u8; 8],
}

#[repr(C)]
struct NotifyIconData {
    size: u32,
    hwnd: Handle,
    id: u32,
    flags: u32,
    callback_message: u32,
    icon: Handle,
    tip: [u16; 128],
    state: u32,
    state_mask: u32,
    info: [u16; 256],
    timeout: u32,
    info_title: [u16; 64],
    info_flags: u32,
    guid: Guid,
    balloon_icon: Handle,
}

#[link(name = "user32")]
extern "system" {
    fn RegisterClassW(class: *const WndClass) -> u16;
    fn CreateWindowExW(ex_style: u32, class: *const u16, title: *const u16, style: u32, x: i32, y: i32, w: i32, h: i32, parent: Handle, menu: Handle, instance: Handle, param: *const c_void) -> Handle;
    fn DefWindowProcW(hwnd: Handle, message: u32, wparam: usize, lparam: isize) -> isize;
    fn GetMessageW(msg: *mut Msg, hwnd: Handle, min: u32, max: u32) -> i32;
    fn TranslateMessage(msg: *const Msg) -> i32;
    fn DispatchMessageW(msg: *const Msg) -> isize;
    fn PostMessageW(hwnd: Handle, message: u32, wparam: usize, lparam: isize) -> i32;
    fn FindWindowW(class: *const u16, title: *const u16) -> Handle;
    fn RegisterWindowMessageW(name: *const u16) -> u32;
    fn CreatePopupMenu() -> Handle;
    fn AppendMenuW(menu: Handle, flags: u32, id: usize, text: *const u16) -> i32;
    fn TrackPopupMenu(menu: Handle, flags: u32, x: i32, y: i32, reserved: i32, hwnd: Handle, rect: *const c_void) -> i32;
    fn DestroyMenu(menu: Handle) -> i32;
    fn GetCursorPos(point: *mut Point) -> i32;
    fn SetForegroundWindow(hwnd: Handle) -> i32;
    fn LoadImageW(instance: Handle, name: *const u16, kind: u32, w: i32, h: i32, flags: u32) -> Handle;
    fn LoadIconW(instance: Handle, name: *const u16) -> Handle;
    fn GetSystemMetrics(index: i32) -> i32;
    fn OpenClipboard(owner: Handle) -> i32;
    fn CloseClipboard() -> i32;
    fn EmptyClipboard() -> i32;
    fn GetClipboardData(format: u32) -> Handle;
    fn SetClipboardData(format: u32, data: Handle) -> Handle;
    fn GetClipboardSequenceNumber() -> u32;
}

#[link(name = "shell32")]
extern "system" {
    fn Shell_NotifyIconW(message: u32, data: *const NotifyIconData) -> i32;
}

#[link(name = "kernel32")]
extern "system" {
    fn GetModuleHandleW(name: *const u16) -> Handle;
    fn GlobalAlloc(flags: u32, bytes: usize) -> Handle;
    fn GlobalLock(mem: Handle) -> *mut c_void;
    fn GlobalUnlock(mem: Handle) -> i32;
}

#[link(name = "advapi32")]
extern "system" {
    fn RegSetKeyValueW(key: Handle, sub_key: *const u16, name: *const u16, kind: u32, data: *const c_void, size: u32) -> i32;
    fn RegDeleteKeyValueW(key: Handle, sub_key: *const u16, name: *const u16) -> i32;
    fn RegGetValueW(key: Handle, sub_key: *const u16, name: *const u16, flags: u32, kind: *mut u32, data: *mut c_void, size: *mut u32) -> i32;
}

const CLASS_NAME: &str = "PhoneSyncTray";
const WM_CLOSE: u32 = 0x10;
const WM_ENDSESSION: u32 = 0x16;
const WM_LBUTTONUP: u32 = 0x202;
const WM_RBUTTONUP: u32 = 0x205;
const WM_NULL: u32 = 0;
/// The tray icon sends this to our window, with the mouse message or `NIN_BALLOONUSERCLICK` in `lparam`.
const WM_TRAY: u32 = 0x8001;
/// A second copy of the program sends this to the first, which then shows its window.
const WM_OPEN: u32 = 0x8002;
const NIN_BALLOONUSERCLICK: isize = 0x405;
const NIM_ADD: u32 = 0;
const NIM_MODIFY: u32 = 1;
const NIM_DELETE: u32 = 2;
const NIF_MESSAGE: u32 = 1;
const NIF_ICON: u32 = 2;
const NIF_TIP: u32 = 4;
const NIF_INFO: u32 = 0x10;
const MF_STRING: u32 = 0;
const MF_CHECKED: u32 = 8;
const MF_SEPARATOR: u32 = 0x800;
const TPM_RIGHTBUTTON: u32 = 2;
const TPM_RETURNCMD: u32 = 0x100;
const IMAGE_ICON: u32 = 1;
const SM_CXSMICON: i32 = 49;
const SM_CYSMICON: i32 = 50;
const IDI_APPLICATION: usize = 32512;
/// The number the icon group has in the exe (see build.rs).
const ICON_RESOURCE: usize = 1;
const MENU_OPEN: usize = 1;
const MENU_AUTOSTART: usize = 2;
const MENU_QUIT: usize = 3;

static WINDOW: AtomicIsize = AtomicIsize::new(0);
static ICON: AtomicIsize = AtomicIsize::new(0);
static TASKBAR_CREATED: AtomicU32 = AtomicU32::new(0);
static ON_ACTION: OnceLock<Box<dyn Fn(TrayAction) + Send + Sync>> = OnceLock::new();

fn wide(text: &str) -> Vec<u16> {
    text.encode_utf16().chain(std::iter::once(0)).collect()
}

/// Copies `text` into a fixed buffer as UTF-16, cut to fit and ended with a zero.
fn fill<const N: usize>(text: &str) -> [u16; N] {
    let mut out = [0u16; N];
    for (slot, unit) in out.iter_mut().take(N - 1).zip(text.encode_utf16()) {
        *slot = unit;
    }
    out
}

fn icon_data(flags: u32) -> NotifyIconData {
    // SAFETY: every field of the structure is a number, an array of numbers or a handle, for which all zeros is a valid value.
    let mut data: NotifyIconData = unsafe { std::mem::zeroed() };
    data.size = std::mem::size_of::<NotifyIconData>() as u32;
    data.hwnd = WINDOW.load(Ordering::SeqCst);
    data.id = 1;
    data.flags = flags;
    data
}

fn add_icon() {
    let mut data = icon_data(NIF_MESSAGE | NIF_ICON | NIF_TIP);
    data.callback_message = WM_TRAY;
    data.icon = ICON.load(Ordering::SeqCst);
    data.tip = fill("PhoneSync");
    // SAFETY: `data` is a complete NOTIFYICONDATAW and its window handle is ours.
    unsafe { Shell_NotifyIconW(NIM_ADD, &data) };
}

/// The program's icon at the size the tray uses, or the plain application icon when the exe has none (a build for another system).
fn load_icon() -> Handle {
    // SAFETY: the calls only read their arguments; a resource number is passed as a pointer value, which is how Windows wants it.
    unsafe {
        let instance = GetModuleHandleW(std::ptr::null());
        let icon = LoadImageW(instance, ICON_RESOURCE as *const u16, IMAGE_ICON, GetSystemMetrics(SM_CXSMICON), GetSystemMetrics(SM_CYSMICON), 0);
        if icon != 0 {
            icon
        } else {
            LoadIconW(0, IDI_APPLICATION as *const u16)
        }
    }
}

fn act(action: TrayAction) {
    if let Some(on_action) = ON_ACTION.get() {
        on_action(action);
    }
}

unsafe extern "system" fn window_proc(hwnd: Handle, message: u32, wparam: usize, lparam: isize) -> isize {
    match message {
        WM_TRAY => match lparam as u32 {
            WM_LBUTTONUP => act(TrayAction::Open),
            m if m as isize == NIN_BALLOONUSERCLICK => act(TrayAction::Open),
            WM_RBUTTONUP => show_menu(hwnd),
            _ => {}
        },
        WM_OPEN => act(TrayAction::Open),
        // The installer closing the program for an upgrade, or Windows shutting down.
        WM_CLOSE => act(TrayAction::Quit),
        WM_ENDSESSION if wparam != 0 => act(TrayAction::Quit),
        m if m == TASKBAR_CREATED.load(Ordering::SeqCst) => add_icon(), // Explorer restarted and lost our icon
        _ => return DefWindowProcW(hwnd, message, wparam, lparam),
    }
    0
}

fn show_menu(hwnd: Handle) {
    // SAFETY: a standard pop-up menu made, shown and destroyed on this thread, with strings that outlive the calls.
    unsafe {
        let menu = CreatePopupMenu();
        AppendMenuW(menu, MF_STRING, MENU_OPEN, wide("Open PhoneSync").as_ptr());
        AppendMenuW(menu, MF_STRING | if autostart_enabled() { MF_CHECKED } else { 0 }, MENU_AUTOSTART, wide("Start with Windows").as_ptr());
        AppendMenuW(menu, MF_SEPARATOR, 0, std::ptr::null());
        AppendMenuW(menu, MF_STRING, MENU_QUIT, wide("Quit").as_ptr());
        let mut at = Point { x: 0, y: 0 };
        GetCursorPos(&mut at);
        SetForegroundWindow(hwnd); // without this the menu does not close when the user clicks elsewhere
        let chosen = TrackPopupMenu(menu, TPM_RIGHTBUTTON | TPM_RETURNCMD, at.x, at.y, 0, hwnd, std::ptr::null());
        PostMessageW(hwnd, WM_NULL, 0, 0);
        DestroyMenu(menu);
        match chosen as usize {
            MENU_OPEN => act(TrayAction::Open),
            MENU_AUTOSTART => {
                let _ = set_autostart(!autostart_enabled());
            }
            MENU_QUIT => act(TrayAction::Quit),
            _ => {}
        }
    }
}

/// If PhoneSync is already running, asks it to show its window and returns true. The caller then exits.
pub fn wake_running_copy() -> bool {
    // SAFETY: the class name outlives the call; the handle is only used for a message.
    unsafe {
        let other = FindWindowW(wide(CLASS_NAME).as_ptr(), std::ptr::null());
        other != 0 && PostMessageW(other, WM_OPEN, 0, 0) != 0
    }
}

/// Puts the icon in the tray and handles its menu on a thread of its own. `on_action` is called from that thread.
pub fn start_tray(on_action: impl Fn(TrayAction) + Send + Sync + 'static) {
    let _ = ON_ACTION.set(Box::new(on_action));
    std::thread::spawn(|| {
        let class_name = wide(CLASS_NAME);
        // SAFETY: standard window creation and message loop on one thread; `class` and its strings live as long as the loop.
        unsafe {
            let instance = GetModuleHandleW(std::ptr::null());
            let class = WndClass { style: 0, proc: window_proc, class_extra: 0, window_extra: 0, instance, icon: 0, cursor: 0, background: 0, menu_name: std::ptr::null(), class_name: class_name.as_ptr() };
            RegisterClassW(&class);
            // A window that is never shown: it only receives the tray icon's messages.
            let hwnd = CreateWindowExW(0, class_name.as_ptr(), class_name.as_ptr(), 0, 0, 0, 0, 0, 0, 0, instance, std::ptr::null());
            WINDOW.store(hwnd, Ordering::SeqCst);
            ICON.store(load_icon(), Ordering::SeqCst);
            TASKBAR_CREATED.store(RegisterWindowMessageW(wide("TaskbarCreated").as_ptr()), Ordering::SeqCst);
            add_icon();
            let mut msg: Msg = std::mem::zeroed();
            while GetMessageW(&mut msg, 0, 0, 0) > 0 {
                TranslateMessage(&msg);
                DispatchMessageW(&msg);
            }
        }
    });
}

/// Takes the icon out of the tray. Windows would otherwise leave a dead icon until the mouse passes over it.
pub fn remove_tray() {
    let data = icon_data(0);
    // SAFETY: `data` is a complete NOTIFYICONDATAW.
    unsafe { Shell_NotifyIconW(NIM_DELETE, &data) };
}

/// A pop-up notification from the tray icon. Windows 10 and 11 show it like any other notification, with
/// PhoneSync's name and icon. Windows cuts the title at 63 and the text at 255 characters.
pub fn notify(title: &str, text: &str) {
    let mut data = icon_data(NIF_INFO);
    data.info_title = fill(title);
    data.info = fill(text);
    // SAFETY: `data` is a complete NOTIFYICONDATAW.
    unsafe { Shell_NotifyIconW(NIM_MODIFY, &data) };
}

const RUN_KEY: &str = r"Software\Microsoft\Windows\CurrentVersion\Run";
const RUN_VALUE: &str = "PhoneSync";
const HKEY_CURRENT_USER: Handle = 0x8000_0001u32 as i32 as isize;
const REG_SZ: u32 = 1;
const RRF_RT_REG_SZ: u32 = 2;

/// What goes in the Run key: this program, started without its window. The installer writes the same.
fn run_command() -> std::io::Result<String> {
    Ok(format!("\"{}\" --background", std::env::current_exe()?.display()))
}

pub fn autostart_enabled() -> bool {
    let (key, name) = (wide(RUN_KEY), wide(RUN_VALUE));
    // SAFETY: with no data buffer the call only reports whether the value exists.
    unsafe { RegGetValueW(HKEY_CURRENT_USER, key.as_ptr(), name.as_ptr(), RRF_RT_REG_SZ, std::ptr::null_mut(), std::ptr::null_mut(), std::ptr::null_mut()) == 0 }
}

pub fn set_autostart(on: bool) -> Result<(), String> {
    let (key, name) = (wide(RUN_KEY), wide(RUN_VALUE));
    // SAFETY: the strings outlive the calls, and the data size is that of the buffer.
    let status = unsafe {
        if on {
            let command = wide(&run_command().map_err(|e| e.to_string())?);
            RegSetKeyValueW(HKEY_CURRENT_USER, key.as_ptr(), name.as_ptr(), REG_SZ, command.as_ptr().cast(), (command.len() * 2) as u32)
        } else {
            RegDeleteKeyValueW(HKEY_CURRENT_USER, key.as_ptr(), name.as_ptr())
        }
    };
    match status {
        0 | 2 => Ok(()), // 2: not there, so already off
        other => Err(format!("Windows refused (error {other})")),
    }
}

const CF_UNICODETEXT: u32 = 13;
const GMEM_MOVEABLE: u32 = 2;

/// A number that changes whenever anything is put on the clipboard. Reading it does not touch the clipboard's contents.
pub fn clipboard_sequence() -> u32 {
    // SAFETY: takes no arguments.
    unsafe { GetClipboardSequenceNumber() }
}

/// Opens the clipboard, trying again for a moment because another program may have it open.
fn open_clipboard() -> bool {
    for _ in 0..10 {
        // SAFETY: no window owns the clipboard while we read or write it, which is allowed.
        if unsafe { OpenClipboard(0) } != 0 {
            return true;
        }
        std::thread::sleep(std::time::Duration::from_millis(20));
    }
    false
}

/// The text on the clipboard, or None when there is none (or something else, like a picture, is on it).
pub fn clipboard_text() -> Option<String> {
    if !open_clipboard() {
        return None;
    }
    // SAFETY: the clipboard is open, so the handle stays valid until it is closed; the text is copied out before that, and it ends with a zero as CF_UNICODETEXT requires.
    unsafe {
        let handle = GetClipboardData(CF_UNICODETEXT);
        let mut text = None;
        if handle != 0 {
            let start = GlobalLock(handle).cast::<u16>();
            if !start.is_null() {
                let mut length = 0;
                while *start.add(length) != 0 {
                    length += 1;
                }
                text = Some(String::from_utf16_lossy(std::slice::from_raw_parts(start, length)));
                GlobalUnlock(handle);
            }
        }
        CloseClipboard();
        text
    }
}

/// Replaces the clipboard's contents with this text. Returns false if Windows would not let us.
pub fn set_clipboard_text(text: &str) -> bool {
    let units = wide(text);
    if !open_clipboard() {
        return false;
    }
    // SAFETY: the memory is made to hold exactly `units`; once SetClipboardData succeeds it belongs to Windows, otherwise it is left to leak (a few KB, only on failure).
    unsafe {
        EmptyClipboard();
        let memory = GlobalAlloc(GMEM_MOVEABLE, units.len() * 2);
        let mut done = false;
        if memory != 0 {
            let target = GlobalLock(memory).cast::<u16>();
            if !target.is_null() {
                std::ptr::copy_nonoverlapping(units.as_ptr(), target, units.len());
                GlobalUnlock(memory);
                done = SetClipboardData(CF_UNICODETEXT, memory) != 0;
            }
        }
        CloseClipboard();
        done
    }
}
