# My earlier island for Windows

This is "Dynamic Island for Windows - Fork", version 1.5.1 of 20 December 2026. It is a complete island on its own.

> [!NOTE]
> **Looking for the newest one?** New work goes into [Dynamic Island for Windows](https://github.com/devcode90/Dynamic-Island-for-Windows) itself. To use it with your phone, follow the [front page](../README.md#set-it-up-in-five-minutes). The island on this page reaches the phone only through a [relay](../relay/README.md), not straight over your Wi-Fi.

![Bluetooth devices and Galaxy Buds](../docs/previews/board-bluetooth.png)

![Clipboard tab and File Tray](../docs/previews/board-clipboard.png)

<table>
  <tr>
    <td width="33%" align="center" valign="top"><img src="../docs/previews/weather-sky.png" width="100%" alt="The sun's path, the moon and the day's numbers"><br><br>Weather with a living sky</td>
    <td width="33%" align="center" valign="top"><img src="../docs/previews/air-quality.png" width="100%" alt="Air quality with each pollutant and the last 24 hours"><br><br>Air quality</td>
    <td width="33%" align="center" valign="top"><img src="../docs/previews/transfers.png" width="100%" alt="Three downloads with speed and time left"><br><br>Downloads, with the time left</td>
  </tr>
</table>

## New in 1.5

### Music and lyrics
![The player, full lyrics and the Lyrics tab](../docs/previews/board-music.png)

The player takes the album's colours and shows the line being sung. Shuffle, repeat and a button for the full lyrics
are on it too. A heart that saves the song to your Liked Songs needs your own free Spotify Client ID (set up once,
the steps are in the setting).

**Song Map:** with synced lyrics, the progress bar shows verse, chorus and bridge. Hover a part to see its first line,
or click **Chorus** to jump to the next one.

![Song Map](../docs/previews/song-map.gif)

**Lyrics that perform:** louder words get bolder, held notes stretch, and ad-libs float away.

![Performing lyrics](../docs/previews/performing-lyrics.gif)

**A breath before the chorus:** the pill draws in, then blooms on the chorus's first word.

![Chorus bloom](../docs/previews/chorus-bloom.gif)

**Liquid island:** a download that starts while music plays splits off as a droplet and merges back when it's done.
The edge fills green when you plug in the charger.

![Liquid island](../docs/previews/liquid-island.gif)

**Song change:** the pill shows the new song for a moment.

![Song change](../docs/previews/song-peek.gif)

### Touchpad gestures
**Two-finger swipe** left or right on the island skips to the next or previous song, on the closed pill and on the
open pages.

![Two-finger song swipe](../docs/previews/song-swipe.gif)

**Edge slides:** with the pointer on the island, slide one finger along the touchpad's left edge for brightness or its
right edge for volume. Needs a precision touchpad and, for brightness, a built-in screen.

![Edge slides](../docs/previews/edge-slides.gif)

### Sound
**Sound tab:** every app with its own volume, live level and mute button, and one click to switch the PC's output.

![Sound tab](../docs/previews/sound-tab.gif)

**An output for each app:** keep Spotify on your earbuds and send a game to the speaker. This uses a Windows interface
that isn't documented, so a future Windows update could break it.

![An output for each app](../docs/previews/app-outputs.gif)

**Smart audio:** music turns down when another app plays over it, then comes back. During a call it pauses, and the
pill shows the call's length with a microphone button.

![Smart audio](../docs/previews/smart-audio.gif)

### Everyday
**Quick settings:** right-click for one scrolling page with all the menu's options. Shift+right-click opens the
classic menu.

![Quick settings](../docs/previews/quick-settings.gif)

**Notifications** queue up instead of replacing each other, login codes get **Copy code**, and a click opens the app.

![Notifications](../docs/previews/notifications.gif)

**While you were away:** after 10 minutes or more locked, one card sums up what you missed.

![While you were away](../docs/previews/away-card.gif)

**Lock, keep awake, internet:** music pauses when the PC locks and plays again when you're back, **Keep awake** stops
the PC sleeping, and a pill tells you when the internet drops and returns.

![Pause on lock, Keep awake and internet alerts](../docs/previews/lock-awake-internet.gif)

**Continue on phone:** move the song from the PC to your phone, and bring it back. Needs Spotify Premium and the
Spotify Client ID. Waking Spotify on the phone also needs Island Drop and phone app 1.2.3 or later.

![Continue on phone](../docs/previews/continue-on-phone.gif)

The pictures and GIFs here are drawn by the mod's own code from made-up songs, apps and messages, not captured from
anyone's screen. The touchpad, lock screen and phone next to the island are illustrations. To make them again, see
[Tests](#tests). Each feature also has its own picture in [`../docs/previews/`](../docs/previews/).

## Also in this fork
- **Mic mute:** Ctrl+Alt+M mutes every microphone at once, with a red mic-off icon while an app uses it muted.
- **Phone status:** the phone's battery on the island, and **Ring my phone** (alarm volume, even on silent).
- **Bluetooth devices tab:** every connected device with its battery, any brand, and a low-battery pill at 20% and 10%.
- **Samsung Galaxy Buds:** battery for each bud and the case, ANC / Ambient / Off, Find, and a 9-band
  equalizer with Samsung's preset curves read from the buds and draggable custom curves. The connect pill shows
  each bud and the case. [`test/buds-probe.ps1`](test/buds-probe.ps1) is a standalone check that the PC can talk to a pair of Buds.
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
- **Karaoke lyrics**, lit word by word. Click the line being sung in the full lyrics view to sync a song yourself; the
  island remembers it. **Sync Assist** (experimental, off by default) listens to the song and tries to do it for you.

## Get it running

You don't add this on top of the original. You run it **instead** of the original.

1. Install [Windhawk](https://windhawk.net) (free) and open it.
2. Open [`dynamic-island-for-windows.wh.cpp`](dynamic-island-for-windows.wh.cpp), click **Raw**, then press **Ctrl+A**
   and **Ctrl+C** to copy the whole file.
3. In Windhawk, click **Create a new mod**. Select everything in the editor (**Ctrl+A**), paste (**Ctrl+V**), then click
   **Compile mod** and **Exit editing mode**. The island appears at the top of the screen.
4. **Already have another Dynamic Island?** Switch it **off** under **Installed mods**. With both on you get two islands on
   top of each other. Settings don't carry over.

**With your phone:** set up a [relay](../README.md#3-different-networks-add-a-relay-optional). In Windhawk, open the fork's
**Details** → **Settings**, turn on **Island Drop** under **Modules**, paste the address into **Island Drop relay URL** and
click **Save settings**. Then right-click the island → **Island Drop** → **Pair phone…**, and scan the code with the
[Island app](https://github.com/youraverageguy-123/island-drop/releases/latest).

### Updating
- **The island:** copy the new `dynamic-island-for-windows.wh.cpp` the same way, open the fork's **Edit**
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

The pictures: `node mod\test\build-showcase.mjs`, then
`python mod\test\showcase_board.py mod\test\build\shots docs\previews`. The GIFs: record the `real-` scenes with
`mod\test\build-mockups.mjs`, then run `mod\test\readme_gifs.py` (each file's first lines say how).

## Credits
- **Island Drop** (relay, phone apps, and the Island Drop parts of the mod), the mic mute, the Bluetooth devices tab
  and the Galaxy Buds controls, the Transfers card, the Clipboard tab and File Tray sending, the living-sky weather
  and Air Quality tabs, the karaoke timing, everything under *New in 1.5*, and the README pictures:
  [youraverageguy-123](https://github.com/youraverageguy-123).
- **Galaxy Buds protocol:** the public notes of [Galaxy Buds Client](https://github.com/timschneeb/GalaxyBudsClient)
  were the reference (independent implementation, no code copied).
- **Dynamic Island for Windows**, the mod this is forked from: [Himanshu (devcode90)](https://github.com/devcode90/Dynamic-Island-for-Windows) and the contributors listed in the mod's readme. MIT licensed.
