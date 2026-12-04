# Island Drop

Send files both ways between the PC and an Android phone through the Dynamic Island, over any
internet connection. Pair once with a QR code; after that it's Share → Island on the phone, and
"Send to phone" on the PC. End-to-end encrypted: the relay only stores ciphertext, for at most 24 h.
Runs on Cloudflare's free plan with no card. Big files (movies of tens of GB) stream through while
both devices are online; for huge files on the same home Wi-Fi, LocalSend is faster.

| Folder | What it is |
|---|---|
| [`PROTOCOL.md`](PROTOCOL.md) | Wire format and crypto, shared by all three sides |
| [`relay/`](relay/) | Cloudflare Worker + Durable Object (no R2), and the phone app (PWA) it serves |
| [`mod/`](mod/) | The Windhawk mod "Dynamic Island for Windows - Fork" with Island Drop built in |
| [`android/`](android/) | The native Android app (Share → Island, notifications, history, clipboard, Ring my phone) |

![Island Drop](docs/previews/board-island-drop.png)

![Bluetooth devices and Galaxy Buds](docs/previews/board-bluetooth.png)

![Clipboard tab and File Tray](docs/previews/board-clipboard.png)

![Weather, air quality and Transfers](docs/previews/board-weather-transfers.png)

These pictures are drawn by the mod's own renderer from sample data (`node mod\test\build-showcase.mjs`, then
`python mod\test\showcase_board.py mod\test\build\shots docs\previews`), not captured from anyone's screen.
Each feature also has its own picture in [`docs/previews/`](docs/previews/).

## Also in this fork
- **Mic mute:** Ctrl+Alt+M mutes every microphone at once, with a red mic-off icon while an app uses it muted.
- **Phone status:** the phone's battery on the island, and **Ring my phone** (alarm volume, even on silent).
- **Bluetooth devices tab:** every connected device with its battery, any brand, and a low-battery pill at 20% and 10%.
- **Samsung Galaxy Buds:** battery for each bud and the case, ANC / Ambient / Off, Find, and a 9-band
  equalizer with Samsung's preset curves read from the buds and draggable custom curves. The connect pill shows
  each bud and the case. `mod/test/buds-probe.ps1` is a standalone check that the PC can talk to a pair of Buds.
- **Clipboard to phone:** a **To phone** button on the clipboard pill sends what you just copied, screenshots
  (Win+Shift+S) included. Optional automatic sync puts text you copy on the phone's clipboard (off by default;
  never text a password manager marks private). Optionally, links shared from the phone open straight away.
- **Copy what arrives:** a file from the phone gets **Copy · Open · Show** on its pill. Copy puts it on the
  clipboard as a file (paste into Explorer, chats, mail) and, for images, as a picture (paste into Paint, Word,
  chats). Received photos and screenshots are copied automatically (setting *Island Drop copies received images*).
- **Clipboard tab:** everything you copied today (text, pictures, files), kept encrypted with your Windows account
  and cleared at midnight. Click a row to copy it again, Ctrl+click to pick several, and send the picked ones (or
  all of today's) to the phone. Right-click → Island Drop also sends the latest copy or today's copies.
- **File Tray:** paste a screenshot to park it as a PNG, Ctrl+click to pick files, and send them to the phone one
  by one (folders as their files, never zipped).
- **Transfers:** what is downloading, uploading or copying (browsers, download managers, torrents, Steam, the
  Store, File Explorer) with speed, progress and time left, without admin rights or touching other apps' memory.
  Pause a download manager or torrent client from the island (it is slowed through a job object, not frozen), and
  find finished downloads in a history. Paths and titles never go into logs.
- **Weather and air quality:** a living sky drawn for the real conditions and the next hours, and an Air Quality
  tab (India, US or EU index, each pollutant, the last 24 hours) from Open-Meteo.
- **Karaoke lyrics** that follow the singer's voice rather than only the line timings.

## Get it running

Got this link from a friend? This fork is a complete island on its own, everything the original
"Dynamic Island for Windows" does plus the features above. You don't add it on top of the original; you run it
**instead** of the original.

### 1. The island (5 minutes, no phone needed)
1. Install [Windhawk](https://windhawk.net) (free) and open it.
2. Open [`mod/dynamic-island-for-windows.wh.cpp`](mod/dynamic-island-for-windows.wh.cpp) here on GitHub, click
   **Raw**, then press **Ctrl+A** and **Ctrl+C** to copy the whole file.
3. In Windhawk, click **Create a new mod** (on the Explore page). Select everything in the editor (**Ctrl+A**),
   paste (**Ctrl+V**), then click **Compile mod** and **Exit editing mode**. The island appears at the top of
   the screen.
4. **Already use the original Dynamic Island?** In Windhawk → **Installed mods**, switch the original
   "Dynamic Island for Windows" **off** (keep it installed if you want to switch back later). With both on you
   get two islands on top of each other. Settings don't carry over: set yours again under the fork's
   **Details** → **Settings**.

That's it for everything on the PC: media, lyrics, weather and air quality, Transfers, the Clipboard tab,
Bluetooth and Galaxy Buds, mic mute. The steps below are only for sending files to and from an Android phone.

### 2. A relay (once)
Island Drop sends files through a small relay on Cloudflare's free plan. Files are end-to-end encrypted,
so whoever runs the relay can't read them. Pick one:
- **Use your friend's relay:** ask the person who sent you this link for their relay URL. Easiest, but you
  share their free daily allowance (about 70 GB a day for everyone together).
- **Run your own** (10 minutes, free, no card): install [Node.js](https://nodejs.org) (LTS), download this repo
  (**Code** → **Download ZIP**, then unzip it), open PowerShell in the `relay` folder and run these one by one:
  ```powershell
  npm install
  ```
  ```powershell
  npx wrangler login
  ```
  ```powershell
  npx wrangler deploy
  ```
  `wrangler login` opens the browser to sign in to (or create) a free Cloudflare account. The last command
  prints your relay URL, like `https://island-drop.<name>.workers.dev`. More in [`relay/README.md`](relay/README.md).

### 3. Turn on Island Drop
In Windhawk, open the fork's **Details** → **Settings**. Under **Modules**, turn on **Island Drop**, paste the
relay URL into **Island Drop relay URL**, and click **Save settings**.

### 4. The phone (Android 10 or later)
1. On the phone, download `Island.apk` from the
   [latest release](https://github.com/youraverageguy-123/island-drop/releases/latest) and open it. Allow
   "Install unknown apps" when Android asks.
2. On the PC, right-click the island → **Island Drop** → **Pair phone…**. In the Island app, tap
   **Scan pairing QR** and scan the code.
3. In the app under **Permissions**, allow all four (notifications, battery unrestricted, display over other
   apps, usage access) so files still arrive while the phone sleeps. Details in
   [`android/README.md`](android/README.md).

Now share any file on the phone → **Island**, or drop a file on the **Send to phone** half of the island on
the PC. Where files land: on the PC, right-click the island → **Island Drop** → **Choose save folder…**; on
the phone, **Receiving** → **Save files to**.

No app? Scan the pairing code with the phone camera instead, open it in Chrome and tap **Install app** for the
web app, then under **Receiving** turn **Notifications** on.

### Updating
- **The island:** copy the new `mod/dynamic-island-for-windows.wh.cpp` the same way, open the fork's **Edit**
  in Windhawk, paste over everything and **Compile mod** again. Your settings stay.
- **The phone app** tells you when there's a new version.
- **Your own relay:** download the repo again and run `npx wrangler deploy` in `relay`.

### If something's off
- **Compile failed:** the copy was cut short. Copy from the **Raw** page with Ctrl+A so you get the whole file.
- **Two islands, or none:** check that exactly one of the original and the fork is switched on.
- **Phone says it can't reach the relay:** check the URL in the settings (it starts with `https://`) and that
  both devices are online.

## Tests
```powershell
cd relay; npm install; npx wrangler dev --ip 127.0.0.1 --port 8787
```
In a second terminal:
```powershell
cd relay; npm test
```
```powershell
cd mod\test; npm install; node run.mjs
```
`relay` tests play both the phone and the PC in Node, including the live signals (battery, ring, delivery). `node mod\test\karaoke.mjs` checks the karaoke timing
estimate on its own (pass a lyrics cache file to see it on a real song). `mod\test` compiles the mod's Island Drop core
block (crypto, HTTP, WebSocket, QR) on its own with Windhawk's clang and runs it against the same
relay, cross-checked with the phone's crypto and an independent QR decoder. It also unit-tests the Galaxy Buds
protocol core with frames captured from a real Buds3 Pro.

## Credits
- **Island Drop** (relay, phone apps, and the Island Drop parts of the mod), the mic mute, the Bluetooth devices tab
  and the Galaxy Buds controls, the Transfers card, the Clipboard tab and File Tray sending, the living-sky weather
  and Air Quality tabs, the karaoke timing, and the README pictures:
  [youraverageguy-123](https://github.com/youraverageguy-123).
- **Galaxy Buds protocol:** the public notes of [Galaxy Buds Client](https://github.com/timschneeb/GalaxyBudsClient)
  were the reference (independent implementation, no code copied).
- **Dynamic Island for Windows**, the mod this is forked from: [Himanshu (devcode90)](https://github.com/devcode90/Dynamic-Island-for-Windows) and the contributors listed in the mod's readme. MIT licensed.
