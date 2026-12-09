# SZ Files (mobile): specification

Owner's request (2026-12-07, Raph): a very fast file explorer for Android phones and tablets. Excellent indexing,
instant semantic search with filters, everything a desktop file explorer like Nautilus does, the Shenzhen Files left
pane, remote storage, Shenzhen Friends built in, AI control that the person approves, folder sharing with friends,
tabs and split views, the SZ updater, published in public under casimir-engineering, sent to Raph through SZ Friends.

## Identity

| | |
|---|---|
| App name | **SZ Files** |
| Package | `com.intuition.szfiles` (debug/test builds may add a suffix, see § Build) |
| Repo | `casimir-engineering/sz-files-mobile`, **public**, GPL-3.0-or-later (Friends core is Apache-2.0) |
| Local checkout | `/Users/raph/Projects/sz-files-mobile` |
| Min / target SDK | minSdk 29 (Android 10), targetSdk 35 |
| Signing | `~/.android/debug.keystore` (pass `android`), the key SZ Cast and SZ Tunnel use, so the updater can install over |
| Release asset | `SZFiles.apk` + `SHA256SUMS.txt` on GitHub release `v<version>`; first release `0.1` |
| Devices | Phones and tablets, including Raph's POCO F7 (Android 15) and a Boox Note Air 4C (e-ink, Android 13) |

No employer or client names anywhere in this repo or its history. User-facing text follows the owner's rule: written for the
reader and their question at that spot, never about the mechanism.

## Tech

- Kotlin, Jetpack Compose, Material 3, Gradle (Kotlin DSL), version catalog. Coroutines + Flow. No DI framework: one
  `AppGraph` object holds singletons.
- Reuse mature libraries rather than write our own: sshj (SFTP), Apache commons-net (FTP/FTPS), dav4jvm or
  sardine-android (WebDAV), smbj (SMB), Apache commons-compress + zip4j (archives), Coil 3 (thumbnails, video frames),
  requery `sqlite-android` (bundled SQLite with FTS5 + trigram), ONNX Runtime Android (embeddings), NanoHTTPD or Ktor
  CIO (local MCP server), Media3 (audio/video preview). Material Files (GPL-3.0) may be read for ideas and code may be
  taken with attribution where it saves time.
- Storage access: `MANAGE_EXTERNAL_STORAGE` (All files access), asked on first run with one clear screen. Android/data
  and Android/obb are closed to apps on Android 11+: optional Shizuku support opens them (and eject); without it those
  folders are left out quietly.

## Modules (one Gradle module per workstream, so agents work in parallel without touching each other's files)

| Module | Owner workstream | Contents |
|---|---|---|
| `:core` | scaffold | Models (`FileEntry`, `Location`, `VPath`), the virtual file system interface (`Vfs`, `VfsProvider`), file operations queue interface, settings store, `AppGraph`, extension points (`Feature` registry: home sections, left-pane sections, settings pages, search sources) |
| `:app` | ui | Activity, navigation, theme, home, browser, tabs/split panes, left pane, dialogs, previews, file operations UI |
| `:local` | ui | Local provider (java.nio, fast listing), storage volumes, trash, archives, thumbnails |
| `:index` | index | Indexer service, database, unified Download, recents, most used, search engine, semantic embeddings, filters |
| `:remote` | remote | SFTP, FTP/FTPS, WebDAV, Nextcloud, SMB, cloud apps through Android's document providers; saved servers, credentials |
| `:friends` | friends | Embedded Shenzhen Friends (JNI to the Rust core), Friends panel, send to friend, folder sharing, friends' shared folders as a provider |
| `:agents` | mcp | MCP server, approvals, authorized apps, activity log, relay client, on-device API |
| `:updates` | scaffold | `com.intuition.updates` copied verbatim from `sz-cast/src/com/intuition/updates` (the fingerprint the release checks must match) |

Each feature module registers itself through `:core`'s `Feature` registry; `:app` renders what is registered.

## Home screen (phone portrait; tablet shows the same in the right pane)

Top to bottom, each row horizontally scrollable, a header with "See all" opening the full view:

1. **Unified Download**, 2 rows: the newest downloaded files from every app merged in one place, newest first, each
   tile a preview with the source app's small icon. Sources: Android's Download folder (and subfolders), every
   browser (Chrome, Firefox, Edge, Samsung, Quark, UC, Via…), WeChat (`Download/WeiXin`, `Pictures/WeiXin`, older
   `tencent/MicroMsg/Download`, Android/data when Shizuku allows), WhatsApp (`Android/media/com.whatsapp/WhatsApp/Media/*`),
   Telegram, QQ, DingTalk, Feishu/Lark, Bluetooth, Quick Share/Nearby, LocalSend, Shenzhen Friends received files,
   screenshots excluded. Detection: a table of known paths per app plus MediaStore's `OWNER_PACKAGE_NAME` and
   `RELATIVE_PATH` for files any app saved under Download. "Unified Download" is also a virtual folder: browse,
   sort, filter by source app, share it with friends.
2. **Recent**, 1 row of about 5 files with large previews (opened or modified recently, by this app or others).
3. **Most used folders**, 2 rows: ranked by how often and how recently the person opens them (frecency).
4. **Favorites**, 1 row: what the person starred or pinned (files and folders).
5. **Search bar at the bottom**, always reachable by the thumb. It accepts a query or a path (`/sdcard/DCIM`,
   `~/Download`, `Download/WeiXin`, `sftp://host/path`, `friends://name/…`): a path opens that folder.

## Search

- Index everything on local volumes (names, paths, type, size, dates, source app, EXIF date/place, text content of
  text/markdown/code/PDF/Office files up to a size cap). Remote and friends' folders: indexed as browsed (cached).
- Initial index from MediaStore's Files table (seconds) then a full walk for what MediaStore misses; incremental with
  MediaStore observers + inotify (`FileObserver`) on watched folders + a cheap rescan when charging.
- **Instant**: name/path matches update on every keystroke (target < 16 ms per keystroke on 200k files), using FTS5
  trigram (works for Chinese) plus a prefix index; results show while typing.
- **Semantic**: a small multilingual embedding model (English, Chinese, French), int8, run on device with ONNX
  Runtime; vectors for names + paths + content snippets, brute-force cosine in memory; merged with the instant results
  ~100 ms after typing pauses. Model ≤ ~30 MB in the APK, or downloaded once from this repo's release assets with a
  SHA-256 check if larger.
- **Filters** as chips under the bar: type (folders, images, videos, audio, documents, archives, APKs), date, size,
  location (internal, SD, USB, servers, friends), source app, starred. Plain words in the query become filters
  ("pdf from wechat last week", "微信 上周 pdf", "photos de juin").
- Results open in place, show their folder, and support every file action.

## Browser (everything Nautilus does)

List and grid views with zoom; sort by name/size/type/date (folders first option); hidden files toggle; editable path
bar with breadcrumbs; back/forward/up; multi-select (long press, drag-select, select all/invert; on tablets with a
keyboard/mouse: Shift/Ctrl click, rubber band); cut/copy/paste/move to/copy to with a progress panel, pause/cancel and
conflict choices (replace, skip, keep both, apply to all); rename and batch rename (pattern, numbering, find/replace);
delete to Trash with restore and empty, or delete permanently; new folder, new file; compress (zip, 7z, tar.gz) and
extract (zip, 7z, tar.*, rar read); properties (size with live count, dates, permissions, checksums); open with / set
default; share; install APKs; star; bookmarks; undo/redo of file operations; drag and drop between tabs/panes and to
other apps; thumbnails for images, video, PDF, APK icons, audio covers; quick preview (images with zoom/swipe, video,
audio, text/code, PDF, archives' contents); storage usage per volume; keyboard shortcuts on tablets (Ctrl+C/X/V/Z,
Ctrl+T new tab, Ctrl+W, Ctrl+L path, Ctrl+F search, F2 rename, Delete, Alt+arrows).

## Tabs and split views

Both phone and tablet: tabs (a strip, swipe between, long-press to close/reorder) and a second pane.
Split direction follows the window: side by side when the window is wider than tall (tablets, phones in landscape,
foldables), top/bottom when taller than wide. Drag files between panes; "copy to other pane".

## Left pane (Shenzhen Files sidebar)

The same places as the desktop Shenzhen Files sidebar by default (read `shenzhen-apps/apps/files` for its default
shortcuts): Recent, Starred, Home (internal storage), Documents, Download (plus Unified Download), Music, Pictures,
Videos, Trash; then every disk: internal storage, SD cards, USB drives, each mounted network location, with an
**Eject** button on removable and mounted ones (network: disconnect; USB/SD: unmount through Shizuku when granted,
otherwise open the system page that ejects it); then saved servers, "Connect to Server…", and Friends.
Phone: opens from the left edge or the menu button. Tablet (≥ 600 dp wide): always shown, collapsible.

## Remote storage

SFTP (password or key, host-key check on first connect), FTP/FTPS, WebDAV, Nextcloud (server URL → sign in through
Nextcloud's own login page, app password stored), SMB, and cloud apps installed on the device (Google Drive, OneDrive,
Dropbox, Box…) through Android's document picker. Credentials encrypted with Android Keystore. Remote folders behave
like local ones (browse, copy both ways, open, thumbnails, search within).

## Shenzhen Friends

- Friends runs inside the app (embedded Rust core, the mode Shenzhen 3D's Android app uses), same identity rules
  and the same Friends panel as the other SZ apps (reuse the shared React panel from `apps/3d/src/friends` in a
  WebView if that is faster than a native one).
- Send files and folders to a friend or to one's own devices from any selection.
- Received files appear in Unified Download.
- **Folder sharing**: the person can let a friend browse chosen folders (any folder in the hierarchy, or Unified
  Download), each with its subfolders, read-only by default, revocable, listed in Settings › Shared with friends.
  The friend sees "<Name>'s shared folders" in the left pane and browses/copies from them like a server.
  Protocol: a negotiated extension of the Friends protocol (new ADR in `apps/pdf/portable/friends/docs/adr`),
  never breaking released peers.

## AI control (MCP)

- The app is an MCP server so AI agents can browse, search, read, organise and share files. Tools: list, stat,
  search (with filters), read (text, size-capped; images as thumbnails), write, mkdir, copy, move, rename, trash,
  unified_download, recent, favorites, send_to_friend, open_on_screen.
- **Every agent must be approved on the device.** A new agent's first request shows a sheet on the phone: who
  (name, how it connects), what it asks (read only / read and write, which folders), Allow / Deny. Approved agents
  are listed in Settings › AI access with scope, last use, activity log, and Revoke. Tokens are per agent.
- Connections:
  1. **USB debugging** (Claude Code, Codex, any desktop agent): `adb forward` to the local server; a one-line setup
     (`tools/szfiles-mcp` prints the `claude mcp add …` line and does the forward).
  2. **Same Wi-Fi**: off by default; pairing code.
  3. **Claude app, ChatGPT app, claude.ai, any remote MCP client**: a public HTTPS connector URL through a small relay
     on our server (meerkat), with OAuth where the authorization step is the approval sheet on the phone.
  4. **Apps on the same device**: an Android API (bound service/intent) guarded by the same approved list
     (package + signing certificate).

## Updates and release

`com.intuition.updates` exactly as in SZ Cast/SZ Tunnel (notification when a release is out, Settings › Check for
updates, one tap installs). `release.sh <version> [--publish]` modelled on `sz-cast/release.sh`: release notes in
`release-notes/<version>.md` (highlights, `---`, details), updater fingerprint check against `updater-tested.sha256`,
APK named `SZFiles.apk`. README with the big green "Download for Android" button
(`releases/latest/download/SZFiles.apk`), screenshots (phone + tablet) from the emulator, install steps.

## Design

Speed first, then a design pass: a UX agent researches the best mobile file managers and writes `docs/DESIGN.md`
(tokens, layouts for phone/tablet/split, components, motion, e-ink friendliness); the beautification pass applies it
at the end. Light and dark themes; looks at home next to the other SZ apps.

## Performance targets

Cold start to a usable home < 400 ms on the POCO F7; folder of 10k files lists < 150 ms; search keystroke < 16 ms;
scrolling 60/120 fps with thumbnails; indexing never janks the UI (background thread, low priority, pauses on battery
saver).

## Build and test rules (all agents)

- `./gradlew :app:assembleDebug -PidSuffix=<name>` builds an app with package `com.intuition.szfiles.<name>` and
  label "SZ Files <name>" so several agents can install side by side on the shared emulators.
- Shared emulators, started by the lead, never killed by agents: phone `emulator-5600` (AVD `szf_phone`), tablet
  `emulator-5602` (AVD `szf_tablet`). The Boox tablet (adb serial `3c497e37`) and Raph's phone are for the lead only.
  `adb` is `~/Library/Android/sdk/platform-tools/adb`.
- No unit tests, suites or rigs: check each feature once by driving the real app (adb input, uiautomator dump,
  screenshots you actually look at). Short checks (10–15 s); no sounds.
- Commit in small slices on your own branch in your own worktree; the lead merges to `main`.
