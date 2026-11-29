# Island for Android

The native phone app for Island Drop. It replaces the web app (`relay/public/`) on the phone for the parts a
web app can't do:

- **Share → Island sends straight away**, with a progress notification and Cancel.
- **Files from the PC arrive while the app is closed.** A small card pops up at the top of the **home screen**.
  Anywhere else (another app, or the lock screen) you get a heads-up notification. Both have **Pause** and
  **Decline**. Doing nothing accepts. Declining stops the transfer, deletes it from the relay, and leaves nothing
  on the phone. Tapping outside the card, or swiping it up, only hides it.
- **Choose where files go:** any folder (system folder picker), or the default `Downloads/Island`.
- **The PC sees the phone's battery** (expanded clock, plus a pill on plug / unplug / full / low), and
  **Ring my phone** on the PC rings it at alarm volume for up to a minute, even on silent. Stop it from the
  notification, from the pill on the PC, or from the same menu.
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
3. Under **Permissions**, allow all four:
   - **Notifications**: the pop-ups.
   - **Battery: Unrestricted**: otherwise Android (and Samsung's battery saver) cuts the connection while the
     phone sleeps.
   - **Display over other apps** and **Usage access**: for the small card on the home screen. Without them you
     get the notification instead.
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
The APK lands in `app\build\outputs\apk\release\` (signed with the debug key, for sideloading).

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
