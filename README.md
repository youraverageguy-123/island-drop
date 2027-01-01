<h1 align="center">🏝️ Island for Android</h1>

<p align="center"><b>Your Android phone and your Windows PC, joined by one small island.<br>No cable, no account, no ads.</b></p>

<p align="center">
  <a href="https://github.com/youraverageguy-123/island-drop/releases/latest"><b>Download the app</b></a> ·
  <a href="#set-it-up-in-five-minutes">Set it up</a> ·
  <a href="#what-it-does">What it does</a> ·
  <a href="#privacy">Privacy</a> ·
  <a href="#good-to-know">Good to know</a> ·
  <a href="https://github.com/youraverageguy-123/island-drop/issues">Report a problem</a>
</p>

<p align="center"><img src="docs/previews/app/hero.webp" width="100%" alt="Five screens of the app: a photo arriving around the camera, the shared tray, Home with the newest photos, the clicker, and a signature written with a finger"></p>

<p align="center">
  <a href="https://github.com/youraverageguy-123/island-drop/releases/latest"><img src="https://img.shields.io/github/v/release/youraverageguy-123/island-drop?style=flat-square&label=version&color=3f6fd8" alt="Newest version"></a>
  <img src="https://img.shields.io/badge/Android-10_or_later-3a4358?style=flat-square" alt="Android 10 or later">
  <img src="https://img.shields.io/badge/Windows-10_and_11-3a4358?style=flat-square" alt="Windows 10 and 11">
  <img src="https://img.shields.io/badge/size-under_4_MB-3a4358?style=flat-square" alt="Under 4 MB">
  <img src="https://img.shields.io/badge/encrypted-end_to_end-3a4358?style=flat-square" alt="Encrypted from end to end">
</p>

Flick a photo upwards and it is on your PC. Drop a file on the PC's island and it comes out of an island around your phone's camera. **Island** is the phone half of [Dynamic Island for Windows](https://github.com/devcode90/Dynamic-Island-for-Windows). On the same Wi-Fi the two talk to each other directly, and only they can read what they send.

<table>
  <tr>
    <td width="50%" align="center" valign="top"><b>Flick it to the PC</b><br><img src="docs/previews/app/flick.gif" width="100%" alt="A photo flicked upwards in the app, and a green tick when the PC has it"><br>Your newest photos are on the first page. Flick one up, and it is gone to the PC.</td>
    <td width="50%" align="center" valign="top"><b>It arrives around the camera</b><br><img src="docs/previews/app/arrives.gif" width="100%" alt="A photo from the PC growing out of the phone's camera, with Open, Share and Copied"><br>Over any app, with <b>Open</b> and <b>Share</b>. A picture is already copied, ready to paste into a chat.</td>
  </tr>
</table>

## Why you'll like it

- **Two codes and you're done.** Scan one to get the app and one to connect it. No sign-up, no e-mail address, no password.
- **It is there when you need it.** Share to **Island** from any app on the phone. Drag anything onto the island on the PC. Files also arrive while the app is closed.
- **Nobody in between.** On your own Wi-Fi nothing goes through the internet, and everything is encrypted from end to end.
- **More than files.** Your phone becomes a clicker, a scanner, a signature pad and a place for your tickets. Your PC can ring it when it has slipped behind the sofa.
- **You can change your mind.** Sent the wrong file? Take it off the phone again right after sending.
- **Small and quiet.** Under 4 MB, no ads and no tracking. All the code is here.

## Set it up in five minutes

### 1. The island on your PC

Island Drop is part of the next version of [Dynamic Island for Windows](https://github.com/devcode90/Dynamic-Island-for-Windows), which is waiting in [pull request 237](https://github.com/devcode90/Dynamic-Island-for-Windows/pull/237). You can already use it:

1. Install [Windhawk](https://windhawk.net) (free) and open it.
2. Open [the island's code](https://raw.githubusercontent.com/youraverageguy-123/Dynamic-Island-for-Windows/quick-settings-sound-lyrics/dynamic-island-for-windows.wh.cpp). Press **Ctrl+A**, then **Ctrl+C**. It is one long file, so give the page a moment to load.
3. In Windhawk, click **Create a new mod**. In the editor press **Ctrl+A**, then **Ctrl+V**, then click **Compile mod** and **Exit editing mode**. The island appears at the top of the screen.

> [!IMPORTANT]
> Do you already have **Dynamic Island for Windows**? Switch the old one off in Windhawk under **Installed mods**, or you get two islands on top of each other.

### 2. The app on your phone

1. On the PC, hover over the island, scroll to **Phone** and press **Set up**.
2. Scan the first code with your phone's camera and open the file it downloads. Android asks whether your browser may install apps, because Island isn't in the Play Store. You can also download `Island.apk` from the [newest release](https://github.com/youraverageguy-123/island-drop/releases/latest).
3. Open **Island**, tap **Scan code** and scan the second code. The two are connected.
4. Allow what the app lists under **Permissions**, so that files also arrive while the phone sleeps.

<p align="center"><img src="docs/previews/app/phone-setup.gif" width="70%" alt="Two codes to scan on the island, then the phone is connected"></p>

> [!TIP]
> **Try this first**
>
> - Flick a photo upwards on the app's Home page.
> - Drag a file onto the island on the PC and let go on **To phone**.
> - Share something to **Island** from any other app.

### 3. Different networks? Add a relay (optional)

On the same Wi-Fi you don't need this. To send while the phone is on mobile data or another Wi-Fi, the two can meet at a small relay on Cloudflare's free plan. It only ever holds encrypted data, for at most 24 hours, and whoever runs it can't read your files.

**Use a friend's.** Ask them for its address. You share the free daily allowance, which is about 70 GB for everyone together.

**Or make your own.** It takes ten minutes, is free and needs no card:

1. Install [Node.js](https://nodejs.org) (LTS).
2. Download this page's files with **Code → Download ZIP** and unzip them.
3. Open PowerShell in the `relay` folder and run these one after the other:

```powershell
npm install
```
```powershell
npx wrangler login
```
```powershell
npx wrangler deploy
```

`wrangler login` opens your browser to sign in to Cloudflare or make a free account. The last command prints your relay's address, like `https://island-drop.<name>.workers.dev`. More about it is in [`relay/README.md`](relay/README.md).

**Then tell the island.** Open the island's settings in Windhawk, paste the address into **Island Drop relay address** and click **Save settings**. Connect the phone once more: right-click the island → **Island Drop** → **Show the code again**.

## What it does

### Send and receive

<table>
  <tr>
    <td width="50%" align="center" valign="top"><b>From the PC to the phone</b><br><img src="docs/previews/app/drop-send.gif" width="100%" alt="A photo dragged onto the island and let go on To phone"><br>Drag a file onto the island and let go on <b>To phone</b>.</td>
    <td width="50%" align="center" valign="top"><b>Take back</b><br><img src="docs/previews/app/take-back.gif" width="100%" alt="A sent photo taken back from the phone"><br>The wrong file? Take it off the phone again right after sending.</td>
  </tr>
  <tr>
    <td width="50%" align="center" valign="top"><b>From the phone to the PC</b><br><img src="docs/previews/app/receive.gif" width="100%" alt="Three photos arriving on the island with Copy all, Open and Folder"><br>Share to <b>Island</b>. It lands in Downloads and on the clipboard, ready to paste.</td>
    <td width="50%" align="center" valign="top"><b>Phone page</b><br><img src="docs/previews/app/phone-page.gif" width="100%" alt="The phone's newest photos on the island, and a list with remove and Undo"><br>Your newest photos on the PC, once you allow it, and <b>Ring</b> to find the phone.</td>
  </tr>
  <tr>
    <td width="50%" align="center" valign="top"><b>Shared tray</b><br><img src="docs/previews/app/shared-tray.gif" width="100%" alt="The same files on the PC and on the phone"><br>The same files on both. One only moves when you tap it.</td>
    <td width="50%" align="center" valign="top"><b>A friend without the app</b><br><img src="docs/previews/app/friend.gif" width="100%" alt="A file offered to a friend with a code to scan"><br>Let go on <b>A friend</b>. They scan the code and it opens in their browser.</td>
  </tr>
</table>

Also in the app:

- **Copied for you.** Pictures and, if you like, text you copy on the PC are on the phone's clipboard, ready to paste.
- **Links** you send from the PC can open straight away.
- **History** with search, filters and a photo grid. Swipe right to copy, left to remove, with **Undo**.
- **Your folder.** Everything lands in `Downloads/Island`, or in any folder you choose.
- **Interrupted?** A download goes on where it stopped.

### Your phone helps your PC

<table>
  <tr>
    <td width="50%" align="center" valign="top"><b>Scan a document</b><br><img src="docs/previews/app/scan.gif" width="100%" alt="The phone scanning three pages that arrive as one PDF"><br>Your phone's own camera is the scanner. Several pages arrive as one PDF.</td>
    <td width="50%" align="center" valign="top"><b>Text and links in photos</b><br><img src="docs/previews/app/photo-text.gif" width="100%" alt="Copy the text, open the link or save a PDF from a photo"><br>Copy the words in a photo, open its QR code or save it as a PDF, on your PC.</td>
  </tr>
  <tr>
    <td width="50%" align="center" valign="top"><b>Clicker</b><br><img src="docs/previews/app/clicker.gif" width="100%" alt="The phone becoming the clicker of a slideshow"><br>In a slideshow the phone offers Next, Back, a timer and a red dot you steer by tilting it.</td>
    <td width="50%" align="center" valign="top"><b>Sign with your finger</b><br><img src="docs/previews/app/sign.gif" width="100%" alt="A name written on the phone appears on the PC"><br>Write on the phone, and your name is on the PC. The phone doesn't keep it.</td>
  </tr>
</table>

### Your PC hands things over

<table>
  <tr>
    <td width="50%" align="center" valign="top"><b>Carry on watching</b><br><img src="docs/previews/app/continue-video.gif" width="100%" alt="A YouTube video going on on the phone at the same second"><br>A YouTube video continues on your phone, at the second you left it.</td>
    <td width="50%" align="center" valign="top"><b>Number here, call there</b><br><img src="docs/previews/app/call.gif" width="100%" alt="A phone number copied on the PC, ready to call on the phone"><br>Copy a phone number, and it is in the phone's dialer. You press the button.</td>
  </tr>
  <tr>
    <td width="50%" align="center" valign="top"><b>Your ticket is already there</b><br><img src="docs/previews/app/ticket.gif" width="100%" alt="A downloaded ticket goes to the phone and shows its code"><br>Download a ticket on the PC. Its code is on the phone and opens without internet.</td>
    <td width="50%" align="center" valign="top"><b>Face down, both go quiet</b><br><img src="docs/previews/app/face-down.gif" width="100%" alt="The phone lies on its face and messages on the PC wait"><br>Lay the phone on its face. Messages on the PC wait until you turn it over.</td>
  </tr>
  <tr>
    <td width="50%" align="center" valign="top"><b>Downloads come along</b><br><img src="docs/previews/app/along.gif" width="100%" alt="The phone shows how far the PC's download is"><br>Lock the PC during a download, and the phone shows how far it is.</td>
    <td width="50%" align="center" valign="top"><b>A note on the locked PC</b><br><img src="docs/previews/app/door-note.gif" width="100%" alt="A note on the PC's lock screen, changed from the phone"><br>"Back at three." Change it from your phone when it gets later.</td>
  </tr>
  <tr>
    <td width="50%" align="center" valign="top"><b>Before you miss your alarm</b><br><img src="docs/previews/app/alarm.gif" width="100%" alt="The PC says that the phone's battery won't last until its alarm"><br>The PC tells you in the evening when the phone won't last until it rings.</td>
    <td width="50%" align="center" valign="top"><b>Earbuds, come over</b><br><img src="docs/previews/app/earbuds.gif" width="100%" alt="Earbuds connected to the phone are brought to the PC"><br>A film starts on the PC and your earbuds are on the phone? One click brings them.</td>
  </tr>
</table>

## Like it? Is something wrong?

- **You like it?** Please give this page a ⭐ at the top right, and tell a friend. That is how others find it.
- **Something isn't right, or missing?** Please [open an issue](https://github.com/youraverageguy-123/island-drop/issues/new). Say which phone you have, what you did and what happened. A picture helps.

## Sponsors

Island is free and has no ads. If it makes your day easier, you can [sponsor its development on GitHub](https://github.com/sponsors/youraverageguy-123), once or every month. Everyone who does is thanked here by name, if they like.

<!-- One line for each sponsor, and take the "Nobody yet" line out:  - [Name](https://github.com/name) -->
*Nobody yet. You could be the first.* 💙

## Privacy

- **Only your two devices can read it.** What they send each other is encrypted from end to end with a key that is in the code you scan.
- **No account, no ads, no tracking.** The app contacts your PC, your relay if you set one up, and github.com to ask for a new version. You can switch the last one off.
- **Your photos stay yours.** The newest ones show on your PC only if you allow it, and only on the same Wi-Fi.
- **One exception, and it says so:** the page for **A friend** is not encrypted. It is open only while its code is showing, and only on your Wi-Fi.

What the app asks for, and why:

| Permission | What it is for | Needed? |
| :--- | :--- | :--- |
| **Notifications** | To tell you when something arrives | Yes |
| **Battery: Unrestricted** | So Android doesn't cut the connection while the phone sleeps | Yes |
| **Display over other apps** | The island around the camera, and opening links from the PC. Without it you get a notification | Recommended |
| **All photos** | Your newest photos on the app's Home and on your PC | Only if you want it |
| **Do not disturb** | To quiet the phone too when it lies on its face | Only if you want it |
| **Install unknown apps** | To install its own updates, and apps you send yourself. Android asks every time | Only for that |

There is no camera permission. Scans are taken by your phone's own camera app, and codes are read by Google's code scanner.

## Updates

The app tells you when there is a new version. Nothing is downloaded until you tap **Update**, and it only installs a file that is signed with Island's own key. To look yourself: **Settings → About → Check for updates**.

> [!NOTE]
> Does an older version say **"couldn't read the download's signature"**? Download `Island.apk` from the [newest release](https://github.com/youraverageguy-123/island-drop/releases/latest) once and open it. It installs over the old one, and your PC stays connected.

<details>
<summary><b>Check the file yourself</b></summary>

Every release is signed with the same certificate. Its SHA-256 is:

```
4a97e911ab2275006de1b6c437bae90708efbc2a77432e9b6aa1090a4047d184
```

</details>

## Good to know

| | What to know |
| :--- | :--- |
| **Phones** | Android 10 or later. There is no iPhone app. |
| **Play Store** | The app isn't there, so Android asks before it installs it, and Play Protect may want to scan it first. That is normal. |
| **PC** | Windows 10 or 11 with Windhawk. |
| **Networks** | Both have to be on the same Wi-Fi. Your phone's own hotspot counts. With a [relay](#3-different-networks-add-a-relay-optional) you can send from anywhere. The shared tray, your newest photos on the PC and the page for a friend always need the same Wi-Fi. |
| **Notification** | Android shows one as long as the app stays connected. To hide it, press and hold it and turn its channel off. |
| **One PC at a time** | Scanning another PC's code replaces the first one. |
| **Language** | The app is in English. |

### They don't find each other?

| What you see | What to try |
| :--- | :--- |
| **Looking for your PC** | Open the app on the phone and the **Phone** page on the PC. Both on the same Wi-Fi, no VPN |
| It works only while the app is open | In the phone's settings, set Island's battery use to **Unrestricted** |
| Nothing works in the office, at college or in a hotel | Those networks often keep devices apart. Use your phone's hotspot or a [relay](#3-different-networks-add-a-relay-optional) |
| Windows asked about the firewall | Allow it for private networks. Island uses port 47825, and 47826 for **A friend** |
| **Scanning isn't available** | Your phone has no Google services. Read the code with another scanner and paste its link in the app |
| Two islands on the PC | Switch the older one off in Windhawk |

## For developers

| Folder | What is in it |
| :--- | :--- |
| [`android/`](android/) | The app: Kotlin and Jetpack Compose. How to build, sign and test it |
| [`PROTOCOL.md`](PROTOCOL.md) | How the two talk: pairing, encryption, files and signals |
| [`relay/`](relay/) | The optional relay: a Cloudflare Worker with one Durable Object for each pair, and a small web app |
| [`mod/`](mod/) | My earlier island for Windows, with the tests of the PC side. New work goes into [Dynamic Island for Windows](https://github.com/devcode90/Dynamic-Island-for-Windows) |

Ideas, bug reports and pull requests are welcome.

## Credits

- The app, the protocol, the relay and the phone part of the island: [youraverageguy-123](https://github.com/youraverageguy-123)
- [Dynamic Island for Windows](https://github.com/devcode90/Dynamic-Island-for-Windows), the island on the PC: [Himanshu (devcode90)](https://github.com/devcode90) and its contributors
- The screens above are the real app. The PC's side is drawn by the island's own code, and the phones, hands and mouse pointers beside it are illustrations. The files and names are made up. The photos are real ones from [Pexels](https://www.pexels.com)
