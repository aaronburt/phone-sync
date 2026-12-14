# PhoneSync

Shows your Android phone's notifications (including SMS and RCS) and call log on a Windows PC,
read-only, over the local network. No cloud, no accounts, no analytics.

**v1 has no authentication and no encryption.** Anyone on the same network can read what the
phone sends or post fake events to the PC. Use it only on a network you trust. See the design spec
for the plan to add a bearer key over HTTPS.

## Layout

- `desktop/`: Rust + Slint app. Std-only HTTP server, UDP discovery, small JSON reader.
- `android/`: Kotlin app using only the Android SDK. One debug screen that lists permissions and logs every send.

## Run the desktop app

```
cd desktop
cargo run --release
```

It listens on TCP 47821 (events) and UDP 47820 (discovery). On Windows, allow it through the
firewall on Private networks when asked. `cargo test` runs the unit tests (JSON, state, server, discovery).

## Build the Android app

Open `android/` in Android Studio, or run `gradle assembleDebug` with the Android SDK installed.
Install the APK, then in the app:

1. Open notification access settings and turn PhoneSync on. On Android 13+ a sideloaded app
   may need "Allow restricted settings" first (app info page, top-right menu).
2. Tap Allow call log.
3. Tap Find PCs and pick your PC, or enter its address.

## Wire format

Phone to PC: `POST /events`, `Content-Length` body, JSON `{"events": [ ... ]}`. PC replies 204 (ok) or 400.

| type | fields |
| --- | --- |
| `hello` | `phone` |
| `notifications_snapshot` | `notifications`: list of the objects below, without `type` |
| `notification_posted` | `key`, `package`, `app`, `title`, `text`, `time` (ms since epoch) |
| `notification_removed` | `key` |
| `calls_snapshot` | `calls`: list of `{id, kind, name, number, start, duration}`; `kind` is incoming, outgoing, missed or rejected; `start` in ms, `duration` in seconds |

Discovery: phone broadcasts `PHONESYNC?` to UDP 47820; each PC replies `PHONESYNC! <name> <http port>`.

## Releases

Each app is built and released on its own by GitHub Actions, with its own `Major.Minor` version:

| App | Tag | File |
| --- | --- | --- |
| Android | `android-v1.3` | `phonesync-android-v1.3.apk` |
| Desktop | `desktop-v1.7` | `phonesync-desktop-v1.7-windows-x64.exe` |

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

## Status

- Desktop: window, server and discovery work; tested on Linux against a fake phone. Not yet run on Windows.
  There is no tray icon or toast yet.
- Android: written but **not yet compiled or run**. It needs a first build on a machine with the Android SDK.
