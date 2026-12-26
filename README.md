# PhoneSync

Shows your Android phone's notifications (including SMS and RCS) and call log on a Windows PC,
and lets the PC dismiss, reply to and ring it, over the local network, or through your own MQTT broker when
the two can't reach each other. No third-party cloud, no analytics.

**Everything sent between the phone and the PC is encrypted** with a key that only travels in the pairing
QR code, shown on the PC's screen and read by the phone's camera. It is AES-128-GCM over plain HTTP on the
local network, and the same inside TLS through a relay. Someone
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
- **Home Assistant**, off by default, in its own screen on the phone. It is becoming a drop-in replacement for the [Satellite](https://github.com/aaronburt/satellite) Android app: same topics and device identity over a TLS MQTT server, so **Take over from Satellite** keeps your entities and automations (turn Satellite off first). So far it sends most of Satellite's read-only sensors when the phone is already awake, forwards notifications from the apps you pick, and takes Find my phone, media volume, microphone mute and refresh commands over a held connection. It also covers locate, lock, wrong-unlock alerts, the call log, Wi-Fi name, carrier, app update status and client certificates. Device admin, call reporting and the update check are off until you turn them on. Home Assistant and that server can read what is sent; it is not sealed with the pairing key.
- **Phone status**: battery, charging and Wi-Fi/mobile data show in the sidebar.
- **Per-app filter** on the phone: Choose apps turns off the apps whose notifications should not be sent.
- **Three battery modes** on the phone. **Automatic** stays connected like Always On while the phone is charging; on battery it checks in every 30 seconds only while the screen is on and lets the phone sleep when it is off; at 20% or below, or in Battery Saver, it behaves like On trigger. **On trigger** (the default) sends when a notification or call arrives and when the screen comes on, and lets the phone sleep in between; the PC shows "Last seen ..." while it is quiet. **Always On (Power Hungry)** checks in every 30 seconds and holds the phone awake to do it.
- **Clipboard**, off until both sides turn it on. Text copied on the PC lands on the phone's clipboard within a few seconds in Always On (the phone asks the PC every 3 seconds), or when you next turn the screen on in On trigger. Android does not let an app read the clipboard in the background, so the other way is by hand: Share > PhoneSync, or the Send clipboard button in the app, and it lands on the PC's clipboard.

## Relay (optional)

Any MQTT 5 broker reachable over TLS with a publicly trusted certificate will do, such as Mosquitto 2.1.4 or
later. No plugins or topic rules are needed. A small `mosquitto.conf`:

```
listener 8883
certfile /etc/mosquitto/certs/fullchain.pem
keyfile /etc/mosquitto/certs/privkey.pem
password_file /etc/mosquitto/passwd
```

Create the login with `mosquitto_passwd -c /etc/mosquitto/passwd phonesync`, and add `persistence true` if
messages waiting for a device should survive a broker restart. Port 443 gets through more public Wi-Fi.

On the PC, open **Settings** and fill in **Relay** (`mqtts://host:port`, username, password). The phone receives
these settings, encrypted, the next time it is on the same network as the PC. The phone tries the PC directly
first and uses the broker only when that fails.

On the phone, **Connection settings** changes the PC's local address and port, and the relay. Relay settings saved
there replace the PC's until you choose **Use the PC's settings**. Scanning the QR code again resets both.

The broker sees IP addresses, timing, message sizes and topic names, not contents. Windows 10 has no TLS 1.3,
so a PC on Windows 10 needs a broker that also accepts TLS 1.2.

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
3. Optional: Show contact names and photos (asks for the contacts permission), Choose apps, Share the clipboard.
4. Pair: on the PC, open **Pair a phone** (it opens by itself on first run), scan the code with the phone's
   camera, tap the link it offers, and tap Pair. The key is saved in `%APPDATA%\PhoneSync\secret` on the PC.
   **Make a new key** there disconnects the paired phone.

Nothing the app stores is included in Android backup or device-to-device transfer, so a new phone has to be paired and set up again.

**Pause all sharing** (top of the app, and a button on the notification that shows PhoneSync is running) is a master switch: nothing is sent while it is on, the PC shows "Sharing paused", and your other switches come back as they were when you resume.

## Wire format

Every request is a `POST` with an `X-Time` header (ms since epoch) and a body of a 12-byte random nonce, then
the AES-128-GCM ciphertext, then the 16-byte tag. The additional authenticated data is the path, a space and
the time, such as `/events 1700000000000`. The key is never sent.

Phone to PC: `POST /events`, the encrypted text being JSON `{"events": [ ... ]}`. PC replies 204 (ok, with `X-PC-Run`, a number that changes when the PC app restarts, so the phone knows to send everything again), 400 (unreadable), 401 (not sealed with this key, or a repeat) or 403 (the two clocks differ by more than 5 minutes).

| type | fields |
| --- | --- |
| `hello` | `phone`, `share` (`notifications`, `calls`, `clipboard`: booleans), `battery` (percent), `charging` (boolean), `network` (`wifi`, `mobile`, `ethernet`, `other`, `none`), `paused` (boolean, only sent when true: the phone's master switch is on, so every `share` flag is false and `battery`/`network` are left out), `mode` (`on_trigger` when the phone may go quiet, or absent while it is holding itself awake). Sent every 30 seconds while staying connected or checking in, else when the screen or app comes on |
| `notifications_snapshot` | `notifications`: list of the objects below, without `type` |
| `notification_posted` | `key`, `package`, `app`, `title`, `text`, `time` (ms since epoch) |
| `notification_removed` | `key` |
| `app_icon` | `package`, `size`, `rgba` (base64 of `size` x `size` RGBA pixels) |
| `contact_photo` | `number` (as in the call log), `size`, `rgba` |
| `clipboard` | `text`: put on the PC's clipboard, if the PC has clipboard sharing on |
| `calls_snapshot` | `calls`: list of `{id, kind, name, number, start, duration}`; `kind` is incoming, outgoing, missed or rejected; `start` in ms, `duration` in seconds |

The phone also asks for the PC's clipboard: `POST /clipboard`, the encrypted text being empty the first time and then the id it last got. The PC answers 200 with an encrypted body, whose additional authenticated data is `reply ` followed by the request's nonce. It holds the newest id, and after a line break the text when there is something newer (never on the first question, so old text is not pasted).

For commands the phone keeps one request open: `POST /commands`, the encrypted text being the id of the last command it got (`0` at first). The PC answers as soon as it has something, or after 9 minutes, with an encrypted JSON `{"commands": [ ... ]}` bound to the request's nonce like the clipboard reply. Each command has an `id` and a `type`: `dismiss` (`key`, `time`), `reply` (`key`, `text`), `ring` or `stop_ring`. The phone reports back on `/events` with `command_result` (`id`, `ok`, `error`) for replies and rings, and `ring_stopped`. `hello` carries `control: true` and a notification carries `reply: true` when it can be answered.

Through the relay, the PC and phone share one login and use the topics `<prefix>/<id>/to-pc` and
`<prefix>/<id>/to-phone`, where `<id>` is the first 16 bytes, in hex, of SHA-256 of `phonesync relay topic `
followed by the key. Each MQTT payload is sealed like a request body, with `relay to-pc` or `relay to-phone`
as the additional authenticated data. The text is four parts separated by line breaks: the time sent (ms, and
always rising), the time it expires, the kind (`events`, `commands` or `clipboard`) and the body, which is the
same as over HTTP. A receiver drops anything not newer than the last one it took, or past its expiry. A `hello`
on its own is sent with QoS 0 so it is never queued, everything else with QoS 1. The `resync` command, sent when
the PC app starts, asks the phone to send everything again.

The PC hands the relay settings to the phone in an `X-Relay` header on its reply to `/events`: base64 of
JSON (`host`, `port`, `user`, `password`, `prefix`, or `{}` when off), sealed like the clipboard reply.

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
  includes the file `secret` (the pairing key) and, with a relay, `relay` (its address and login). Neither an upgrade nor an uninstall deletes it; uninstalling
  asks whether to delete it too, and the answer defaults to no. A silent uninstall always keeps it.
- The bare `.exe` and the installed copy share the same key. A key saved by a version from before encryption
  (the file `key`) was sent in the clear, so it is deleted and the phone has to be paired again.
- The update check still opens the release page, where the installer is the first file to download.

## Status

- Desktop: window, server and pairing work; tested on Linux against a fake phone. Not yet run on Windows.
  There is no tray icon or toast yet.
- Android: written but **not yet compiled or run**. It needs a first build on a machine with the Android SDK.
