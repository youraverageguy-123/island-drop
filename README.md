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

## Setup
1. **Relay** — follow [`relay/README.md`](relay/README.md) (`npm install`, `wrangler login`, `wrangler deploy`).
2. **Mod** — in Windhawk: Explore → *Create a new mod*, replace the editor contents with
   `mod/dynamic-island-for-windows.wh.cpp`, then *Compile mod* and enable it. Disable the original
   "Dynamic Island for Windows" so only one island runs.
3. In the fork's settings (Modules): turn on **Island Drop** and paste the relay URL.
4. **Phone** — install the Android app from the
   [latest release](https://github.com/youraverageguy-123/island-drop/releases/latest) (`Island.apk`; see
   [`android/README.md`](android/README.md)). Then right-click the island → **Island Drop** → **Pair phone…**
   and scan the code with **Scan pairing QR** in Island.
   No app? Scan the code with the phone camera instead, open it in Chrome and tap **Install app** for the web
   app; then under **Receiving** turn **Notifications** on.
5. Where files land: on the PC, right-click the island → **Island Drop** → **Choose save folder…** (or
   **Ask where to save each file**); on the phone, **Receiving** → **Save files to**.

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
