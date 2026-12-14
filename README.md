# PhoneSync

Shows your Android phone's notifications (including SMS and RCS) and call log on a Windows PC,
read-only, over the local network. No cloud, no accounts, no analytics.

**Pairing uses a shared key, but there is no encryption.** The PC shows a QR code holding a random key;
the phone scans it and sends the key with every request, and the PC refuses requests without it. The key
and the events travel over plain HTTP, so anyone who can watch your network traffic can read both and can
post fake events. Use it only on a network you trust. HTTPS is planned next (see the design spec).

## Layout

- `desktop/`: Rust + Slint app. Std-only HTTP server, own QR code encoder, small JSON reader.
- `android/`: Kotlin app using only the Android SDK. One debug screen that lists permissions and logs every send.

## Run the desktop app

```
cd desktop
cargo run --release
```

It listens on TCP 47821. On Windows, allow it through the
firewall on Private networks when asked. `cargo test` runs the unit tests (JSON, state, server, pairing, QR code).

## Build the Android app

Open `android/` in Android Studio, or run `gradle assembleDebug` with the Android SDK installed.
Install the APK, then in the app:

1. Open notification access settings and turn PhoneSync on. On Android 13+ a sideloaded app
   may need "Allow restricted settings" first (app info page, top-right menu).
2. Tap Allow call log.
3. Pair: on the PC, open **Pair a phone** (it opens by itself on first run), scan the code with the phone's
   camera, tap the link it offers, and tap Pair. The key is saved in `%APPDATA%\PhoneSync\key` on the PC.
   **Make a new key** there disconnects the paired phone.

## Wire format

Phone to PC: `POST /events` with `Authorization: Bearer <key>`, `Content-Length` body, JSON `{"events": [ ... ]}`. PC replies 204 (ok), 400 (unreadable) or 401 (missing or wrong key).

| type | fields |
| --- | --- |
| `hello` | `phone` |
| `notifications_snapshot` | `notifications`: list of the objects below, without `type` |
| `notification_posted` | `key`, `package`, `app`, `title`, `text`, `time` (ms since epoch) |
| `notification_removed` | `key` |
| `calls_snapshot` | `calls`: list of `{id, kind, name, number, start, duration}`; `kind` is incoming, outgoing, missed or rejected; `start` in ms, `duration` in seconds |

Pairing link in the QR code: `phonesync://pair?h=<IPv4 address>:<port>&k=<32 hex characters>`.

## Releases

Each app is built and released on its own by GitHub Actions, with its own `Major.Minor` version:

| App | Tag | File |
| --- | --- | --- |
| Android | `android-v1.3` | `phonesync-android-v1.3.apk` |
| Desktop | `desktop-v1.7` | `phonesync-setup-v1.7-windows-x64.exe` (installer) and `phonesync-desktop-v1.7-windows-x64.exe` (the bare program, no install) |

- A push to `main` that changes an app (or its workflow) builds that app and publishes a release.
  Pull requests build and test but publish nothing.
- **Major** is the number in `android/MAJOR` or `desktop/MAJOR`. Change it by hand for a big change.
- **Minor** goes up by one on every release of that app, and starts again at 0 when the major changes.
  Android and desktop count separately.
- The Android APK is signed with a debug key that is new on every CI run, so Android refuses to update an
  installed copy: uninstall the old one first. A fixed signing key would fix this.
- Both apps have a **Check for updates** button. It reads the GitHub release list, finds the newest tag for
  its own app, and if that is newer than the running version, the same button opens the release page in the
  browser. Nothing is installed by the app. Desktop fetches with `curl.exe` (built into Windows 10+).

## Windows installer and saved files

- Run `phonesync-setup-vX.Y-windows-x64.exe`. It installs for the current user only (no administrator
  prompt) into `%LOCALAPPDATA%\Programs\PhoneSync` and adds a Start menu shortcut. It is built with
  [Inno Setup](https://jrsoftware.org/isinfo.php) from `desktop/installer/phonesync.iss`.
- To update, run the newer installer over the old one. It closes the running app, replaces the program
  and leaves your saved files alone, so the phone stays paired.
- The app saves everything in one folder, `%APPDATA%\PhoneSync` (code: `desktop/src/config.rs`). Today that
  is a single file, `key` (the pairing key). Neither an upgrade nor an uninstall deletes it; uninstalling
  asks whether to delete it too, and the answer defaults to no. A silent uninstall always keeps it.
- Nothing moved: the key was already in that folder, so an existing pairing carries over to the installed
  version, and the bare `.exe` and the installed copy share the same key.
- The update check still opens the release page, where the installer is the first file to download.

## Status

- Desktop: window, server and pairing work; tested on Linux against a fake phone. Not yet run on Windows.
  There is no tray icon or toast yet.
- Android: written but **not yet compiled or run**. It needs a first build on a machine with the Android SDK.
