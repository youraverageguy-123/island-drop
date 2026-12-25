# Island for Android

The native phone app for Island Drop. It replaces the web app (`relay/public/`) on the phone for the parts a
web app can't do:

- **Home, History and Settings** tabs in the island's black-and-pill look. Home has big Send buttons (photos,
  files, clipboard, typed text), live transfers with speed and time left, and recent items with one-tap Copy.
- **Copy anything you received:** a Copy button on every history item, in the notification and on the pop-up
  card; swipe an item right to copy it. Images from the PC are copied as they arrive (switch: **Copy received
  images**), ready to paste into WhatsApp, Gboard or any app that takes pasted images.
- **History** with search, filters (sent, received, images, files, text), a photo grid, a detail view with a
  large preview, swipe left to remove, and long-press to select several. Clearing the list has Undo too; only the
  bin on selected items can delete the files themselves, and it asks first.
- **Shared tray:** swipe left to take something off, or clear it with the bin, with Undo. The files stay.
- **Share → Island sends straight away** and shows a sheet with what is going, progress, speed and time left
  (close it any time; the notification keeps the progress and Cancel).
- **Files from the PC arrive while the app is closed.** They come out of an island around the camera, over any app;
  several files at once share one pill with one ring.
  Anywhere else (another app, or the lock screen) you get a heads-up notification. Both have **Pause** and
  **Decline**. Doing nothing accepts. Declining stops the transfer, deletes it from the relay, and leaves nothing
  on the phone. Tapping outside the card, or swiping it up, only hides it.
- **Choose where files go:** any folder (system folder picker), or the default `Downloads/Island`.
- **The PC sees the phone's battery** (expanded clock, plus a pill on plug / unplug / full / low), and
  **Ring my phone** on the PC rings it at alarm volume for up to a minute, even on silent. Stop it from the
  notification, from the pill on the PC, or from the same menu.
- **Clipboard from the PC:** with automatic sync on in the PC mod, text you copy on the PC is on the phone's
  clipboard a moment later (switch: **Copy from my PC automatically**). The other way round stays one tap
  (Android doesn't let apps read the clipboard in the background).
- **Sign with your finger:** the PC asks for a signature, the phone becomes a pad, and the ink appears on the PC while you write.
  The phone doesn't keep it.
- **What the PC is doing comes along:** lock the PC, and its focus timer, downloads and exports show here with their progress,
  tell you when they are ready, and leave again when you are back. The timer rings even if the PC is out of reach.
- **Links from the PC can open straight away** (switch: **Open links from my PC**; needs "Display over other apps").
- **Updates itself:** About › **Check for updates** (and once a day by itself) looks at this project's GitHub
  releases. A new APK is only installed if its size and SHA-256 match the release, and Android still asks you to
  confirm. It must also be the same app, a newer version, and signed with Island's key, which Android checks too.
- Interrupted downloads resume where they stopped. The relay's replay protection and direction binding apply
  as on the PC (`PROTOCOL.md`).

It speaks the same protocol as the PC mod and the web app. The battery and ring features use signals
(`PROTOCOL.md` "Signals"), which need the current relay and PC mod.

## Install on the phone
1. On the phone, download `Island.apk` from the
   [latest release](https://github.com/youraverageguy-123/island-drop/releases/latest) and open it. Allow
   "Install unknown apps" for your browser (or file manager) when Android asks. Needs Android 10 or later.
   Or, with USB debugging on: `adb install -r android\dist\Island.apk` (the same APK is in `android/dist/`).
2. Open **Island** and tap **Scan pairing QR**. On the PC: right-click the island → **Island Drop** →
   **Show pairing code** (or **Pair phone…**).
3. Under **Permissions**, allow what it lists:
   - **Notifications**: the pop-ups.
   - **Battery: Unrestricted**: otherwise Android (and Samsung's battery saver) cuts the connection while the
     phone sleeps.
   - **Display over other apps**: for the island around the camera, over any app. Without it you get the
     notification instead.
4. If you used the web app before, remove its home-screen icon (or turn off its notifications), so you don't get
   two pop-ups for the same file.

The app keeps a tiny connection to your relay. Android requires a permanent notification for that. It's in the
silent **Connection** channel; long-press it → turn the channel off to hide it.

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
The release build is shrunk with R8 (`app/proguard-rules.pro`), about 3 MB; the unit tests run on the debug build,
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
