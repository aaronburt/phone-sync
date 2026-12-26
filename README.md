# PhoneSync

Shows your Android phone's notifications (including SMS and RCS) and call log on a Windows PC,
and lets the PC dismiss, reply to and ring it, over the local network. No cloud, no accounts, no analytics.

**Everything sent between the phone and the PC is encrypted** with a key that only travels in the pairing
QR code, shown on the PC's screen and read by the phone's camera. It is AES-128-GCM over plain HTTP. Someone
watching the network can still see that the two devices talk, when, and how much.

## Layout

- `desktop/`: Rust + Slint app. Std-only HTTP server, own QR code encoder, small JSON reader.
- `android/`: Kotlin app using only the Android SDK. One debug screen that lists permissions and logs every send.

## What it does

- **Notifications and call log** from the phone, on the PC. Contact names and photos in the call log when the phone is allowed to read contacts.
- **Dismiss on the PC** (the cross on a notification, or Clear all) clears it on the phone too.
- **Reply from the PC** through the notification's own reply button, so it works for any app that offers one. PhoneSync itself sends no SMS.
- **Ring my phone** plays the alarm sound at full alarm volume for up to a minute, even on silent. Stop it from the PC, from the phone's notification or by unlocking the phone.
- **Windows notifications** for new phone notifications and missed calls (Settings can turn this off).
- **Tray**: closing the window keeps PhoneSync in the tray (right-click: Open, Start with Windows, Quit). Starting it again shows the window.
- **Start with Windows**: a switch in Settings, and a checkbox in the installer. Started this way, only the tray icon shows.
- **Phone status**: battery, charging and Wi-Fi/mobile data show in the sidebar.
- **Per-app filter** on the phone: Choose apps turns off the apps whose notifications should not be sent.
- **Two battery modes** on the phone. **On trigger** (the default) sends when a notification or call arrives and when the screen comes on, and lets the phone sleep in between; the PC shows "Last seen ..." while it is quiet. **Always On (Power Hungry)** checks in every 30 seconds and holds the phone awake to do it.
- **Clipboard**, off until both sides turn it on. Text copied on the PC lands on the phone's clipboard within a few seconds in Always On (the phone asks the PC every 3 seconds), or when you next turn the screen on in On trigger. Android does not let an app read the clipboard in the background, so the other way is by hand: Share > PhoneSync, or the Send clipboard button in the app, and it lands on the PC's clipboard.

## Standard and FCM builds

The Android app comes in two builds with the same app ID and signing key, so one installs over the other.

- **Standard** (`phonesync-android-vX.Y.apk`): no Google libraries.
- **FCM** (`phonesync-fcm-android-vX.Y.apk`): adds Firebase Cloud Messaging, so that a wake-up message can
  make a sleeping phone send its current state. Google sees that a wake-up was sent and when. Nothing sends
  wake-ups yet; that is the planned relay's job. The push token is written to the Activity log.

To build the FCM one with your own Firebase project, put its `google-services.json` in `android/app/src/fcm/`
(CI writes it from the `GOOGLE_SERVICES_JSON` secret). The file's values end up inside the APK. Without it the
build still compiles, but never registers for messages.

## Run the desktop app

```
cd desktop
cargo run --release
```

It listens on TCP 47821. On Windows, allow it through the
firewall on Private networks when asked. `cargo test` runs the unit tests (JSON, state, server, pairing, QR code).

## Build the Android app

Open `android/` in Android Studio, or run `gradle assembleStandardDebug` (or `assembleFcmDebug`) with the Android SDK installed.
Install the APK, then in the app:

1. Open notification access settings and turn PhoneSync on. On Android 13+ a sideloaded app
   may need "Allow restricted settings" first (app info page, top-right menu).
2. Tap Allow call log.
3. Optional: Show contact names and photos (asks for the contacts permission), Choose apps, Share the clipboard.
4. Pair: on the PC, open **Pair a phone** (it opens by itself on first run), scan the code with the phone's
   camera, tap the link it offers, and tap Pair. The key is saved in `%APPDATA%\PhoneSync\secret` on the PC.
   **Make a new key** there disconnects the paired phone.

**Pause all sharing** (top of the app, and a button on the notification that shows PhoneSync is running) is a master switch: nothing is sent while it is on, the PC shows "Sharing paused", and your other switches come back as they were when you resume.

## Wire format

Every request is a `POST` with an `X-Time` header (ms since epoch) and a body of a 12-byte random nonce, then
the AES-128-GCM ciphertext, then the 16-byte tag. The additional authenticated data is the path, a space and
the time, such as `/events 1700000000000`. The key is never sent.

Phone to PC: `POST /events`, the encrypted text being JSON `{"events": [ ... ]}`. PC replies 204 (ok, with `X-PC-Run`, a number that changes when the PC app restarts, so the phone knows to send everything again), 400 (unreadable), 401 (not sealed with this key, or a repeat) or 403 (the two clocks differ by more than 5 minutes).

| type | fields |
| --- | --- |
| `hello` | `phone`, `share` (`notifications`, `calls`, `clipboard`: booleans), `battery` (percent), `charging` (boolean), `network` (`wifi`, `mobile`, `ethernet`, `other`, `none`), `paused` (boolean, only sent when true: the phone's master switch is on, so every `share` flag is false and `battery`/`network` are left out), `mode` (`on_trigger`, or absent for Always On). Sent every 30 seconds in Always On, else when the screen or app comes on |
| `notifications_snapshot` | `notifications`: list of the objects below, without `type` |
| `notification_posted` | `key`, `package`, `app`, `title`, `text`, `time` (ms since epoch) |
| `notification_removed` | `key` |
| `app_icon` | `package`, `size`, `rgba` (base64 of `size` x `size` RGBA pixels) |
| `contact_photo` | `number` (as in the call log), `size`, `rgba` |
| `clipboard` | `text`: put on the PC's clipboard, if the PC has clipboard sharing on |
| `calls_snapshot` | `calls`: list of `{id, kind, name, number, start, duration}`; `kind` is incoming, outgoing, missed or rejected; `start` in ms, `duration` in seconds |

The phone also asks for the PC's clipboard: `POST /clipboard`, the encrypted text being empty the first time and then the id it last got. The PC answers 200 with an encrypted body, whose additional authenticated data is `reply ` followed by the request's nonce. It holds the newest id, and after a line break the text when there is something newer (never on the first question, so old text is not pasted).

For commands the phone keeps one request open: `POST /commands`, the encrypted text being the id of the last command it got (`0` at first). The PC answers as soon as it has something, or after 9 minutes, with an encrypted JSON `{"commands": [ ... ]}` bound to the request's nonce like the clipboard reply. Each command has an `id` and a `type`: `dismiss` (`key`, `time`), `reply` (`key`, `text`), `ring` or `stop_ring`. The phone reports back on `/events` with `command_result` (`id`, `ok`, `error`) for replies and rings, and `ring_stopped`. `hello` carries `control: true` and a notification carries `reply: true` when it can be answered.

Pairing link in the QR code: `phonesync://pair?h=<IPv4 address>:<port>&s=<32 hex characters>`.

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
  is the file `secret` (the pairing key). Neither an upgrade nor an uninstall deletes it; uninstalling
  asks whether to delete it too, and the answer defaults to no. A silent uninstall always keeps it.
- The bare `.exe` and the installed copy share the same key. A key saved by a version from before encryption
  (the file `key`) was sent in the clear, so it is deleted and the phone has to be paired again.
- The update check still opens the release page, where the installer is the first file to download.

## Status

- Desktop: window, server and pairing work; tested on Linux against a fake phone. Not yet run on Windows.
  There is no tray icon or toast yet.
- Android: written but **not yet compiled or run**. It needs a first build on a machine with the Android SDK.
