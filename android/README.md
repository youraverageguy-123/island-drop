# The Island app

Kotlin and Jetpack Compose, Android 10 or later. What it does, with pictures, and how to set it up is on the [front page](../README.md). This page is for building it, and for looking up details.

## What is where in the app

- **Home:** the newest photos (flick one up to send it), **Photos**, **Files**, **Paste** and **Text**, the shared tray, a ticket while it matters, and what was sent and received last, with **Copy** on every item.
- **History:** search, filters (sent, received, images, files, text), a photo grid, and a page for each item with a large preview. Swipe right to copy, left to remove, press and hold to select several. Clearing the list has **Undo** too. Only the bin on selected items can delete the files themselves, and it asks first.
- **Settings:** where files go, **Receive automatically**, **Island around the camera**, what gets copied, links from the PC, **Newest photos on my PC**, **Quiet on its face**, the permissions, **Disconnect**, and updates.
- **Share → Island** sends straight away and shows what is going, its speed and the time left. Close it any time: the notification keeps the progress and **Cancel**.

## How it behaves

- **Files from the PC arrive while the app is closed.** They come out of an island around the camera, over any app. Several files at once share one pill with one ring. On the lock screen, or without "Display over other apps", you get a notification instead. Both have **Pause** and **Decline**. Doing nothing accepts. Declining stops the transfer and leaves nothing on the phone. A tap outside the card only hides it.
- **Interrupted downloads** go on where they stopped.
- **The PC sees the phone's battery**, and **Ring my phone** rings it at alarm volume for up to a minute, even on silent. Stop it on the phone or on the PC.
- **Clipboard:** with automatic sync switched on in the PC's island, text you copy there is on the phone's clipboard a moment later. The other way round stays one tap, because Android doesn't let apps read the clipboard in the background.
- **The connection:** on the same Wi-Fi the app keeps a small connection straight to the PC. With a relay it also keeps one to that. Android requires a permanent notification for it. It is in the silent **Connection** channel. Press and hold it and turn the channel off to hide it.
- **Updates:** the app asks github.com a few times a day whether there is a new version, unless you switch that off. An update is only installed if its size and SHA-256 match the release, and if it is the same app, a newer version and signed with Island's key. Android still asks you to confirm.

It speaks the same protocol as the PC ([`PROTOCOL.md`](../PROTOCOL.md)).

**With a USB cable**, and USB debugging switched on, `adb install -r android\dist\Island.apk` installs the released file, which is also in [`dist/`](dist/).

**Coming from the web app?** Remove its icon from the home screen, or turn off its notifications, so that you don't get two pop-ups for the same file.

## Build
Needs JDK 17+ and the Android SDK (platform 35, build-tools 35). `tools\gradle.ps1` finds them, writes
`local.properties`, and works around a Java-on-Windows bug with spaces in the user folder:
```powershell
powershell -File android\tools\gradle.ps1 assembleRelease
```
This builds `app\build\outputs\apk\release\app-release-unsigned.apk`. To install or publish it, sign it:
```powershell
powershell -File android\tools\sign-release.ps1
```
It asks for the release key's password and writes `dist\Island.apk`.

**The signing key.** Island 1.0 was signed with the PC's Android debug key, whose password is public. From 1.1.0
releases are signed with Island's own release key, through APK Signature Scheme v3 key rotation:
- a proof signed by the old key (`island-lineage.bin`) tells phones the new key may update the app;
- with "rollback" off, once a phone has a release signed this way, an APK signed only with the old debug key
  can't replace it.

The self-updater checks the same thing before handing a download to Android: same package, higher version, and the
installed app's current key in the APK's signing history.

**One-time setup** on the build PC. Run it in your own terminal; it asks you to choose a password:
```powershell
powershell -File android\tools\new-release-key.ps1
```
It creates `island-release.jks` and `island-lineage.bin` in `%USERPROFILE%\.android`. Back up both, and
`debug.keystore` from the same folder, somewhere offline, and keep the password in your password manager. Never
commit them (`.gitignore` blocks `*.jks` and `*.keystore`). Without them no later version can update the app
people already have.

**Every release:** raise `versionCode` and `versionName` in `app/build.gradle.kts`, then build and sign as above.
Attach both `dist\Island.apk` and `dist\update.json` (written by `sign-release.ps1`) to the GitHub release. The app
finds updates through `update.json`, because GitHub's API allows only 60 checks an hour per internet address (a whole
mobile network can share one). It falls back to the API for releases without it.
The release build is shrunk with R8 (`app/proguard-rules.pro`), under 4 MB; the unit tests run on the debug build,
so try a release build on a phone before publishing it.

## Tests
```powershell
powershell -File android\tools\gradle.ps1 testDebugUnitTest
```
- `CryptoInteropTest` checks the Kotlin crypto against the web app's `relay/public/crypto.js` (through Node, with
  `tools/peer.mjs`) in both directions: key derivation, meta (direction binding, freshness, old format
  refused), blocks (order and the final-block flag), and signals (the phone's battery and "ring my phone":
  direction binding, the ±2 min window, replays, tampering).
- `RelayE2ETest` runs against a relay. Start one with `npx wrangler dev --ip 127.0.0.1 --port 8787` in `relay/`,
  then set `$env:BASE="http://127.0.0.1:8787"` before running the tests. Node plays the PC: the WebSocket push,
  receiving a 20 MB file, sending a file and a link to the PC, pause/resume, decline mid-transfer, and resuming
  from a part.
