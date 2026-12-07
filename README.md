# SZ Files

A fast file explorer for Android phones and tablets. Every download from every app lands in one place, search answers
as you type, and your servers and your friends' shared folders open right next to the files on the device. Tabs, a
split view and a left pane make it work like a desktop file manager, and you can let AI apps such as Claude or
ChatGPT find and organise files for you, only after you allow them on the device.

<a href="https://github.com/casimir-engineering/sz-files-mobile/releases/latest/download/SZFiles.apk"><img src="https://img.shields.io/badge/Download%20for-Android-2ea44f?style=for-the-badge&logo=android&logoColor=white" alt="Download for Android" height="46"></a>

Android 10 or later

<p>
<img src="docs/screenshots/phone-home.png" width="32%" alt="Home: Unified Download, Recent and Most used folders">
<img src="docs/screenshots/phone-browser.png" width="32%" alt="A folder of photos in grid view">
<img src="docs/screenshots/phone-search.png" width="32%" alt="Search with results shown while typing">
</p>

<img src="docs/screenshots/tablet-split.png" alt="Tablet with the left pane and two folders side by side">

## Install

1. Open this page on your phone or tablet and tap **Download for Android**.
2. Open `SZFiles.apk` when it finishes. If Android asks, allow your browser to install apps, then tap **Install**.
3. Open SZ Files and allow access to all files.

SZ Files keeps itself up to date: when a new version is out, it lets you know and installs it with one tap.

## Unified Download

The newest files from your browsers, WeChat, WhatsApp, Telegram, QQ, Bluetooth, Shenzhen Friends and other apps, in
one place, each marked with the app it came from. **See all** opens them as one folder you can sort and filter.

<img src="docs/screenshots/tablet-home.png" alt="Tablet home screen">

## Search

Results appear with every letter you type, from file names, folders and the text inside documents, in any language
including Chinese. Plain words become filters: "pdf from wechat", "photos last week", "微信 pdf". Type a path such as
`Download/WeiXin` to go straight to it.

It also finds files by meaning, in English, Chinese and French: "electricity bill" finds `facture_edf_juin.pdf`. This
needs a one-time 110 MB download, which SZ Files fetches by itself on Wi-Fi.

## Browsing and tabs

Everything you expect from a desktop file manager: list or grid, copy, move, rename, Trash with restore, zip and other
archives, properties and undo. Open several tabs, and a second pane beside or below the first. On tablets the left pane
with your places, disks and servers is always there; on phones it slides in from the edge.

<img src="docs/screenshots/tablet-left-pane.png" width="50%" alt="Tablet in portrait with two folders one above the other">

## Servers

**Connect to server…** opens SFTP, FTP/FTPS, WebDAV, Nextcloud and SMB servers, and cloud apps installed on the device.
They work like folders on the device, and the ones you save stay in the left pane.

## Shenzhen Friends and shared folders

Send files and folders to friends and to your other devices; what you receive shows up in Unified Download. Select a folder and choose
**Share with a friend…** to let a friend browse and copy from it. You see who has what in
**Settings › Shared with friends**, and you can stop sharing there at any time.

<img src="docs/screenshots/tablet-friends.png" alt="Friends list on a tablet">

## AI access

AI apps can browse, search, read and organise your files. Every app must be approved on the device first: SZ Files
shows who is asking and what for, and you tap **Allow** or **Deny**. You can see, limit or revoke each app in
**Settings › AI access**.

**Claude Code, Codex and other programs on a computer, over USB.** Turn on USB debugging on the device and
**Settings › AI access › Computer over USB** in SZ Files, plug the device in, then run this on the computer:

```
git clone https://github.com/casimir-engineering/sz-files-mobile && sz-files-mobile/tools/szfiles-mcp
```

Tap **Allow** on the device. The computer then shows the line to paste into Claude Code or Codex.

**Claude, ChatGPT and other AI apps.** In **Settings › AI access**, turn on **Claude, ChatGPT and other AI apps**
and tap **Add Claude** or **Add ChatGPT**. Copy the link it shows and add it to the app as it explains (in Claude:
Settings › Connectors › Add custom connector). The first time the app asks for your files, approve it on the device.

## Privacy

No account, no ads, no tracking: your files and the search index stay on the device.
Files leave it only when you send them to a friend or a server, or when an AI app you approved reads them; links
for Claude and ChatGPT pass through our relay server.

## Build

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## License

GPL-3.0-or-later. See [LICENSE](LICENSE).
