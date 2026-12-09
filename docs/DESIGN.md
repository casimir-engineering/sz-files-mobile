# SZ Files (mobile): design

The beautification pass applies this file to every screen. Mockups in `docs/design/`: `phone-home.png` (light, dark,
e-ink), `phone-browser-selection.png`, `phone-search.png`, `tablet-split.png`, `phone-approval.png`. Sources are the
`*.html` beside them (`sz.css` mirrors the tokens); `python3 docs/design/render.py` re-renders. Where a mockup and
this text disagree, this text wins.

Family: SZ Files is the phone version of desktop Shenzhen Files (Nautilus/libadwaita), so it takes libadwaita's
neutral greys and blue accent. Friends is part of the app and looks it: its panel, Settings › Friends and the Send
and Share sheets take this file's colours (the blue accent included), type, shapes and controls (§ 3, Friends).

## 1. Principles

1. **Fast before pretty.** Nothing waits for an animation. Lists render on the first frame; thumbnails fill in.
   No shimmer, no skeletons, no splash. A screen that has data shows it.
2. **Calm.** Flat tonal surfaces, no shadows, one accent colour used sparingly (selection, current place, primary
   button). Colour belongs to the files (thumbnails, type colours), not to the chrome.
3. **Thumb-first.** Everything done often (search, paste, selection actions, progress) lives in the bottom 30 % of
   a phone. The top bar holds only where you are and rarely used menus.
4. **Dense but quiet.** More files per screen than Material defaults (64 dp rows, 48 dp pane items), with
   hierarchy from size and weight rather than colour or boxes.
5. **One way to do each thing, always in the same place.** Long-press selects. The bottom bar searches. The path
   bar navigates. Stable positions; no actions that move around depending on context.
6. **No clutter.** No cleaner, no "storage tips", no ads, no promo cards, no per-row overflow buttons, no FAB.
7. **Words for the reader.** Every string answers the question the reader has at that spot; if nothing needs
   saying, nothing is shown (owner's rule, `AGENTS.md`).

## 2. Theme setup (Compose)

- `MaterialTheme(colorScheme = SzColors.light|dark|eink|contrastDark, typography = SzType, shapes = SzShapes)`.
- **No dynamic colour.** The fixed palette below keeps the family look and makes e-ink predictable.
- `tonalElevation = 0.dp` and `shadowElevation = 0.dp` on every `Surface`, `TopAppBar`, `NavigationDrawer`,
  `BottomSheet`, `Card`. Separation comes from the surface tones and 1 dp dividers.
- Theme choice: Settings › Appearance: **System** (default), Light, Dark, E-ink. E-ink is picked automatically on
  first run when `Build.MANUFACTURER.equals("ONYX", ignoreCase = true)`; the person can change it.
- Edge-to-edge (`enableEdgeToEdge()`); bars draw under the status and navigation bars and pad with
  `WindowInsets.safeDrawing`. The bottom search band pads with `navigationBars` + `ime`.
- Extra tokens not in `ColorScheme` live in `SzExtraColors` provided by a `CompositionLocal` (`LocalSz`).

## 3. Colour tokens

Light and dark come from libadwaita 1.7 (window/view/sidebar, blue 3/4 accent) adjusted for WCAG AA text.

| Role (M3 name → where it is used) | Light | Dark | E-ink |
|---|---|---|---|
| `background` → window behind panes, home | `#FAFAFB` | `#222226` | `#FFFFFF` |
| `surface` → file list/grid, top bar, search band | `#FFFFFF` | `#1D1D20` | `#FFFFFF` |
| `surfaceContainerLowest` | `#FFFFFF` | `#18181B` | `#FFFFFF` |
| `surfaceContainerLow` → folder cards, property groups | `#F4F4F6` | `#26262A` | `#FFFFFF` + 1 dp border |
| `surfaceContainer` → left pane, tab strip | `#EBEBED` | `#2E2E32` | `#FFFFFF` + 2 dp border |
| `surfaceContainerHigh` → search pill, unselected chips, path pill | `#E4E4E8` | `#36363A` | `#FFFFFF` + 1.5 dp border |
| `surfaceContainerHighest` → pressed/hover, inactive tab hover | `#DADADF` | `#404045` | `#FFFFFF` |
| `onSurface` → file names, titles | `#1E1E22` | `#F4F4F6` | `#000000` |
| `onSurfaceVariant` → meta, icons, section headers | `#5E5E66` | `#A6A6AF` | `#000000` |
| `outline` → input borders, outlined buttons | `#8E8E96` | `#7A7A82` | `#000000` |
| `outlineVariant` → dividers | `#E2E2E6` | `#38383D` | `#000000` |
| `primary` → accent text/icons, filled buttons | `#1C71D8` | `#6AA6EE` | `#000000` |
| `onPrimary` | `#FFFFFF` | `#08213F` | `#FFFFFF` |
| `primaryContainer` → selected rows, current place, selected chips | `#DCE9FB` | `#1E3A5F` | `#000000` |
| `onPrimaryContainer` | `#0B3E7A` | `#D2E4FC` | `#FFFFFF` |
| `secondaryContainer` (M3 uses it for selected chips/drawer items) | = `primaryContainer` | = `primaryContainer` | `#000000` |
| `onSecondaryContainer` | = `onPrimaryContainer` | = `onPrimaryContainer` | `#FFFFFF` |
| `tertiary` → no use of its own: = `primary` | `#1C71D8` | `#6AA6EE` | `#000000` |
| `onTertiary` | `#FFFFFF` | `#08213F` | `#FFFFFF` |
| `tertiaryContainer` → = `primaryContainer` | `#DCE9FB` | `#1E3A5F` | `#000000` |
| `onTertiaryContainer` | `#0B3E7A` | `#D2E4FC` | `#FFFFFF` |
| `error` → destructive buttons, failures | `#C01C28` | `#FF8A80` | `#000000` |
| `onError` | `#FFFFFF` | `#3B0A0A` | `#FFFFFF` |
| `errorContainer` / `onErrorContainer` | `#FBE0E0` / `#7A0F16` | `#5C1A1D` / `#FFDAD6` | `#FFFFFF` / `#000000` |
| `inverseSurface` / `inverseOnSurface` → snackbars | `#2E2E32` / `#F4F4F6` | `#EDEDF0` / `#1D1D20` | `#000000` / `#FFFFFF` |
| `inversePrimary` → snackbar action | `#99C1F1` | `#1C71D8` | `#FFFFFF` |
| `scrim` | `#000000` @ 32 % | `#000000` @ 56 % | `#000000` @ 0 % (no scrim; sheet has 2 dp border) |

Extra (`LocalSz`):

| Token | Light | Dark | E-ink | Use |
|---|---|---|---|---|
| `dialog` | `#FFFFFF` | `#36363A` | `#FFFFFF` | dialogs, sheets, menus container |
| `caution` | `#A15C00` | `#F5B83D` | `#000000` | "can change files" scope, warnings |
| `success` | `#1F8B57` | `#5FD49A` | `#000000` | finished operations |
| `progressTrack` | `#E2E2E6` | `#38383D` | `#FFFFFF` + 1 dp border | progress bar tracks |
| `activePane` | `#1C71D8` | `#6AA6EE` | `#000000` | active pane marker line |

**High-contrast dark** (`contrastDark`, used when the theme is Dark and Android's "High contrast text" is on):
dark values with `background`/`surface` `#000000`, `onSurface` `#FFFFFF`, `onSurfaceVariant` `#D4D4DA`,
`outline`/`outlineVariant` `#FFFFFF` @ 60 %, `primary` `#9AC6FF`, chips and panes keep a 1 dp `#FFFFFF` @ 60 % border.

Rules:

- Accent (`primary`) appears in: selected rows, the current left-pane place, selected chips, the active tab
  marker, the active pane line, links, one filled button per screen. Nowhere else (no tinted bars, no coloured
  headers).
- **Friends** has no colour of its own: it follows these rules like any other screen. Its unread count, avatar
  rings (online, already shared) and the Send/Share-with-friends sheets' filled button are `primary`; Friends rows
  in the left pane are ordinary places. The Friends library draws the panel, Settings › Friends and the sheets
  from this theme: `szFriendsTheme()` (friends/Screens.kt) is `FriendsTheme.fromMaterial()` (the Material theme
  above: blue accent, greys, type scale, corners, outlined fields, segmented buttons, `full` buttons, switches,
  flat surfaces) with SZ Files' own differences: the 56 dp title, menus, dialogs and sheets on `dialog` with the
  `medium` menu corner, and 1 dp `outline` borders on e-ink where light and dark use tones.
- Red (`error`) only for destructive confirms (Delete permanently, Empty Trash) and failures. **Delete** (to Trash)
  in the action bar is a normal icon, not red: it is undoable.

## 4. File-type colours

Every file without a thumbnail shows a **type badge**: 40 dp rounded square (corner 10 dp), fill = type colour at
14 % alpha (light) / 22 % (dark), glyph 22 dp in the type colour. E-ink: white fill, 1.5 dp black border, black
glyph. Folders use the same badge with the filled folder glyph.

| Kind (extensions / MIME) | Icon (`Icons.Rounded.*`) | Light | Dark |
|---|---|---|---|
| Folder | `Folder` | `#3584E4` | `#62A0EA` |
| Image (image/*) | `Image` | `#2190A4` | `#5BC8DB` |
| Video (video/*) | `Movie` | `#9141AC` | `#C38ADB` |
| Audio (audio/*) | `MusicNote` | `#E66100` | `#FFA348` |
| PDF | `PictureAsPdf` | `#E01B24` | `#FF7B7F` |
| Document (doc, docx, odt, rtf, pages, md) | `Description` | `#1C71D8` | `#62A0EA` |
| Spreadsheet (xls, xlsx, ods, csv, numbers) | `TableChart` | `#26A269` | `#57E389` |
| Slides (ppt, pptx, odp, key) | `Slideshow` | `#C88800` | `#F5C211` |
| Archive (zip, 7z, rar, tar.*, gz, xz, zst) | `FolderZip` | `#865E3C` | `#CDAB8F` |
| APK (when icon can't load) | `Android` | `#3A944A` | `#8FF0A4` |
| Code / plain text (txt, log, json, kt, py, …) | `Code` (code), `Article` (text) | `#5E5C64` | `#C0BFC6` |
| CAD / 3D (step, stp, stl, 3mf, obj, f3d) | `ViewInAr` | `#6F8396` | `#A7B8C8` |
| Other | `InsertDriveFile` | `#77767B` | `#B0AFB5` |

## 5. Typography

System font (`FontFamily.Default`: Roboto on most phones, MiSans on HyperOS, CJK fallback automatic). Monospace:
`FontFamily.Monospace`. All metadata and progress numbers use `fontFeatureSettings = "tnum"`.

| Style | Size / line | Weight | Use |
|---|---|---|---|
| `titleLarge` | 22 / 28 sp | 400 | dialog and sheet titles, "SZ Files" on home |
| `titleMedium` | 16 / 24 sp | 500 | home section headers, sheet section titles, property names |
| `titleSmall` | 14 / 20 sp | 500 | current path crumb, tab labels (tablet) |
| `bodyLarge` | 16 / 22 sp | 400 | list row file name, text inputs |
| `bodyMedium` | 14 / 20 sp | 400 | body text, left-pane labels, path crumbs, menu items |
| `bodySmall` | 12 / 16 sp | 400 | tile meta (source · time) |
| `labelLarge` | 14 / 20 sp | 500 | buttons, chips, "See all" |
| `labelMedium` | 12 / 16 sp | 500 | action-bar labels, left-pane section headers (sentence case, not caps) |
| `labelSmall` | 11 / 14 sp | 500 | duration pills, counts on badges |
| `SzType.meta` | 13 / 18 sp | 400, tnum | list row second line, search result folder |
| `SzType.tileName` | 13 / 18 sp | 500 | tile and card names |
| `SzType.path` | 13 / 18 sp | 400, mono | editable path, properties "Where", fingerprints, server addresses |

E-ink: every style +1 sp and weight +100 (400→500, 500→600); `onSurfaceVariant` text is black, so hierarchy comes
from weight and size only.

File names: one line, **middle ellipsis** that keeps the extension (`IMG_2024…0915.jpg`): write a small
`MiddleEllipsisText` (measure with `TextMeasurer`, cut the stem). Tile names: up to 2 lines, end ellipsis but the
extension always shown on line 2.

## 6. Spacing, sizes, shapes, elevation

Spacing scale (dp): `4, 8, 12, 16, 24, 32`. Screen and pane horizontal padding: **16 dp**. Dialog padding: 24 dp.
Gaps between tiles: 8 dp. Gap between home sections: 8 dp (the section header supplies the rest).

| Element | Size (dp) |
|---|---|
| Touch target (any tappable) | ≥ 48 × 48 (icons 24 inside a 48 target; `minimumInteractiveComponentSize()`) |
| Top bar | 56 tall (phone and tablet) |
| Tab strip | 36 (phone), 40 (tablet) |
| Bottom search band | 72 + navigation-bar inset (pill 56, 8 above, 8 below) |
| Selection action bar | 72 + navigation-bar inset |
| List row | 64 (comfortable, default), 56 (compact), 76 (large); leading badge/thumbnail 40 (56 in large) |
| Left-pane item | 48; disk item with usage line 56 |
| Chip | 32 tall, 8 corner, 12 horizontal padding (8 with leading icon) |
| Section header (home) | 40 |
| Progress bar | 4 tall, corner 2 |

Shapes (`SzShapes`): `extraSmall` 4 (duration pills, progress), `small` 8 (list thumbnails, chips, path pill
text field when editing), `medium` 12 (tiles, cards, menus, snackbars, folder cards), `large` 16 (properties
groups, tablet dialogs' inner cards), `extraLarge` 28 (dialogs, bottom sheet top corners), `full` (search pill,
buttons, path pill, selected left-pane item, avatars).

Elevation: **flat**. Only three things get a shadow: the item being dragged (8 dp, 30 % black), dropdown menus
(3 dp, plus a 1 dp `outlineVariant` border in dark), and nothing else. Sheets and dialogs are separated by the
scrim. E-ink: no shadows at all; menus, sheets and dialogs get a 2 dp black border.

## 7. Iconography and thumbnails

- Icon set: **Material Symbols Rounded** shapes via `androidx.compose.material:material-icons-extended`
  (`Icons.Rounded.*`; R8 strips unused). Outline variants (`Icons.Outlined.*` is not mixed in): unselected places
  use the rounded glyph at `onSurfaceVariant`; the selected place uses the same glyph in `onPrimaryContainer`.
- Sizes: 24 dp in bars, 20 dp in the left pane, menus and chips (18 dp chip leading icon), 22 dp in type badges.
- **Thumbnails** (Coil 3): images, video frames (at 1 s), PDF first page, APK icon, audio embedded cover, CAD files
  get the type badge. The thumbnail occupies exactly the badge's box and shape (no size jump).
  - Placeholder is the type badge, never grey. Crossfade 120 ms (0 on e-ink).
  - `ContentScale.Crop`. APK icons: `Fit` inside the badge box on the badge fill.
  - Video: duration pill bottom-right, 4 dp inset, `labelSmall` white on black @ 60 %, corner 4.
  - **Source-app mark** (Downloads, Recent): the source app's launcher icon, 18 dp circle, 2 dp ring of the tile
    background, overlapping the preview's bottom-left corner by 4 dp. Friends-received files show the sender's
    avatar instead, ring in `primary`.
  - Starred: 14 dp filled star, `onSurfaceVariant`, after the meta text (list) or top-right on tiles (on a 20 dp
    circle of `surface` @ 80 %).
  - Request size = displayed size × density, so a 40 dp thumb decodes at ~120 px.

## 8. Shared components

- **SzTopBar** (56): `[leading 48] [title or PathBar, weight 1] [≤ 2 actions 48] [overflow 48]`. Background
  `surface`; a 1 dp `outlineVariant` bottom divider fades in (100 ms) only when content is scrolled under it.
- **PathBar**: a pill (`surfaceContainerHigh`, 40 tall, `full` corner) with crumbs, horizontally scrollable,
  auto-scrolled to the end. Root crumb is the volume icon only (phone, SD, USB, server, friend avatar), never
  `/storage/emulated/0`. Crumbs `bodyMedium` `onSurfaceVariant`; current crumb `titleSmall` `onSurface`;
  separator `ChevronRight` 16 dp. Tap a crumb: go there. Tap the current crumb: folder menu (New folder, New
  file, Select all, Show hidden files, Sort by…, Open in new tab, Split view, Share with friends, Properties).
  Long-press the pill or Ctrl+L: becomes a text field (`SzType.path`, full path selected); Enter goes, Esc/back
  cancels. Drop target: dragging files onto a crumb highlights it (`primaryContainer`) and moves there.
- **SearchBand** (bottom): see § 12.
- **SectionHeader** (40): title `titleMedium` at 16 start; trailing "See all" `TextButton` (`labelLarge`,
  `primary`), 48 target. Header and row both open the full view.
- **Snackbar**: above the search band, 8 dp gap, 16 side margins, `medium` corner, `inverseSurface`, one line +
  one action (`Undo`, `Show`). 4 s; 8 s if it has Undo. One at a time; newer replaces older.
- **Buttons**: `full` corner, 40 tall (48 target). Per screen at most one filled `primary` button.
  Secondary: `OutlinedButton` (1 dp `outline`). Tertiary: `TextButton`. Destructive confirms: filled `error`.
- **Dialog**: M3 `BasicAlertDialog`, `dialog` colour, `extraLarge` corner, width 312–560, 24 padding; buttons
  right-aligned row, or stacked full width when there are 3+ (conflicts).
- **Bottom sheet**: M3 `ModalBottomSheet`, drag handle 32 × 4, top corners 28, max width 640 (centred on tablets).
  On ≥ 840 wide, things that are sheets on phone become dialogs (properties: side sheet 360 at the right edge).

## 9. Phone home (compact width, mockup `phone-home.png`)

Vertical `LazyColumn`, `background` colour, top to bottom:

1. **SzTopBar**: leading Menu (opens left pane), title "SZ Files" (`titleLarge`), trailing overflow (Show hidden
   files, Settings). No search icon (search is at the bottom).
2. Tab strip when there are ≥ 2 tabs (§ 15).
3. **Downloads** (the Unified Download; reader-facing name "Downloads" everywhere). `SectionHeader("Downloads")`
   then `LazyHorizontalGrid(rows = 2)`, height 2 × 128 + 8, content padding 16 horizontal, 8 gaps.
   **Tile 88 wide**: preview 88 × 88 (`medium` corner), 6 gap, name `tileName` 1 line, meta `bodySmall`
   `onSurfaceVariant` 1 line: relative time ("9:41", "Yesterday", "3 Dec"). The source-app mark sits on the
   preview. At 412 dp width 4.1 tiles show, so the next column peeks. Newest first, column-major (top then
   bottom, then next column). Up to 40 items; the last cell is a "See all" tile (88 square, `surfaceContainerHigh`,
   arrow icon + "See all").
4. **Recent**: header "Recent", `LazyRow` of up to 10 **cards 148 wide**: preview 148 × 112 (`medium` corner,
   4:3 crop; documents show the badge centred on the type colour at 10 %), name `tileName`, meta "Opened 9:41" /
   "Edited yesterday". 2.6 cards visible. Row height 152.
5. **Most used folders**: header "Most used folders", `LazyHorizontalGrid(rows = 2)`, **folder cards 168 × 56**:
   `surfaceContainerLow`, `medium` corner, 12 padding, folder badge 32 (corner 8), 12 gap, name `labelLarge`
   1 line, below it the parent folder `bodySmall` ("in Pictures"). Height 2 × 56 + 8. Up to 16 folders.
6. **Favorites**: header "Favorites", one row of 88 tiles (as Downloads). Hidden when empty.
7. 16 dp bottom space, then the **SearchBand** pinned over the list (the list gets bottom content padding =
   band height so the last row is reachable).

Empty sections are not shown (Recent, Most used, Favorites). On a phone with nothing yet the home shows the
Downloads header with "Files you download from any app show up here." (`bodyMedium`, `onSurfaceVariant`, 16
padding) and nothing else.

Tablet: the home is the content of the right pane, same sections, tiles scale: Downloads 3 rows when the pane is
≥ 700 tall; tiles 104 instead of 88, cards 176 × 132.

## 10. Browser: list and grid (mockup `phone-browser-selection.png`)

- **Top bar**: leading Menu (phone) or pane toggle (tablet), PathBar, trailing View toggle (`ViewList` ⇄
  `GridView`), overflow (Sort by…, Show hidden files, Select all, New folder, New file, Split view, Properties).
- **Sort line** (36 tall, scrolls with the list): left a `TextButton` "Name ↑" (the current key and direction;
  menu: Name, Size, Type, Modified, Folders first ✓); right the count "214 items" `bodySmall`. Nothing else.
- **List row (64)**: 16 start, leading 40 badge/thumbnail, 12 gap, two lines centred vertically: name
  `bodyLarge` `onSurface`; meta `SzType.meta` `onSurfaceVariant`:
  - file: `2.4 MB · 9:41` (size, then date: time if today, "Yesterday", weekday within 7 days, "3 Dec", "3 Dec
    2024" if not this year);
  - folder: `12 items · Yesterday`;
  - starred: trailing 14 dp star at 16 end. No other trailing element.
  - No dividers between rows. Pressed: `surfaceContainerHighest`. Focused (keyboard): 2 dp `primary` ring inset 2.
- **Grid**: `LazyVerticalGrid(GridCells.Adaptive(104.dp))`, 16 padding, 8 gaps. Tile: square preview (`medium`
  corner), 6 gap, name `tileName` up to 2 lines **centred**. No meta in grid. Folder tiles: badge glyph 48 dp
  centred on the folder colour at 14 %.
- **Zoom**: pinch (and Ctrl +/−) steps through list compact 56 / comfortable 64 / large 76, and grid 88 / 104 /
  144 / 200 min cell. Remembered per view type, globally (not per folder).
- **Scrollbar**: a fast-scroll thumb (4 × 48, `onSurfaceVariant` @ 50 %, right edge) appears while scrolling
  lists > 3 screens; dragging it shows a bubble with the first letter / month of the row under it.
- **Paste bar**: after Copy/Cut, a 56 bar sits right above the SearchBand on every folder screen:
  `surfaceContainer`, `medium` corner, 8 side margins: text "3 items to copy" / "3 items to move"
  (`bodyMedium`), `TextButton("Cancel")`, filled `Button("Paste here")`. Hidden in places where pasting is
  impossible (Trash, Downloads view, read-only shares) and replaced by nothing.

## 11. Selection mode and action bar

- Enter: long-press a row/tile (haptic `LongPress`), or Select all. Drag after the long-press selects the range;
  auto-scroll within 48 dp of the edges. Tablet + mouse/keyboard: Shift-click range, Ctrl-click toggle, rubber
  band on empty space, Ctrl+A.
- **Top bar becomes**: leading Close (`Close`), title "3 selected" (`titleLarge`, tnum), trailing Select all
  (`SelectAll`), overflow (Invert selection, Select all of this type). Background stays `surface`.
- **Selected row**: background `primaryContainer`; the leading thumbnail stays and gets a 20 dp check circle
  (`primary` fill, white `Check` 14, 2 dp ring in the row colour) overlapping its bottom-right corner by 4 dp. In
  selection mode, unselected rows show a 20 dp empty circle (1.5 dp `outline`) in the same spot.
- **Selected tile**: preview insets 6 dp (scale animation 120 ms), `primaryContainer` 3 dp ring around it, check
  circle 24 dp at the top-left of the preview.
- **Action bar** replaces the SearchBand (same position, 72 tall, `surface`, 1 dp top divider): five equal slots,
  each an icon 24 over a `labelMedium` label, 48 min target:
  **Copy** (`ContentCopy`) · **Move** (`DriveFileMove`) · **Share** (`Share`) · **Delete** (`Delete`) ·
  **More** (`MoreHoriz`).
  - Copy/Move: one pane → selection ends and the Paste bar appears (navigate, then Paste here). Two panes open →
    the label becomes **Copy →** / **Move →** (side by side) or **Copy ↓** / **Move ↑** pointing at the other pane
    (stacked) and acts immediately on the other pane's folder, with an Undo snackbar.
  - Share opens the Share sheet (§ 21): friends and own devices first, then "Other apps".
  - Delete moves to Trash at once, snackbar "Moved 3 items to Trash" + Undo. On storage without Trash (USB,
    servers, friends' folders), a dialog asks first: title "Delete 3 items for good?", body "These can't be
    recovered.", buttons Cancel / filled-error "Delete".
  - More (menu, anchored above the bar): Rename (1 item; F2) / Rename… (batch), Star / Unstar, Compress…,
    Extract here (archives), Copy to…, Move to…, Open with…, Open in new tab (folders), Share with friends
    (folders), Properties. Disabled items are hidden, not greyed.
- Exit: Close, back, or when the selection becomes empty.

## 12. Search (mockup `phone-search.png`)

- **SearchBand**: `surface` band, pill 56 tall, 16 side margins (8 when a trailing button follows), `full` corner,
  `surfaceContainerHigh`. Inside: 16 start, `Search` icon 24 `onSurfaceVariant`, 12 gap, placeholder
  `bodyLarge` `onSurfaceVariant`: "Search or type a path" on home, "Search in Pictures" in a folder. Swipe left/
  right on the pill switches tabs (with ≥ 2 tabs).
- **Focus**: the band rides on the keyboard (`Modifier.windowInsetsPadding(WindowInsets.ime.union(navigationBars))`,
  `adjustResize`). The rest of the screen becomes the results area (`surface`). Leading icon becomes `ArrowBack`
  (closes search); trailing `Close` clears the text when not empty.
- **Filter chips**: one row, 48 tall, directly **above** the pill, horizontally scrollable, 16 padding, 8 gaps:
  1. Scope chip when opened in a folder: "In Pictures" (selected, trailing ✕ removes it → everywhere).
  2. `Type ▾` (Folders, Images, Videos, Audio, Documents, Archives, APKs; multi-select),
  3. `Date ▾` (Today, Last 7 days, Last 30 days, This year, Pick dates…),
  4. `Size ▾` (Under 1 MB, 1–100 MB, Over 100 MB, Over 1 GB),
  5. `Location ▾` (This phone, SD card, USB, each server, each friend),
  6. `App ▾` (source apps that have files: Chrome, WeChat, Telegram…, with their icons),
  7. `Starred` (toggle).
  Unselected: `surfaceContainerHigh`, no border. Selected: `primaryContainer`, label becomes the value ("PDF",
  "Last 7 days", "WeChat"), leading `Check` 18. Dropdowns are M3 `DropdownMenu`s anchored to the chip.
- **Words become filters**: when the query contains words the parser understands ("pdf", "from wechat", "last
  week", "微信", "上周", "photos de juin"), those words are drawn in `primary` in the field and the matching chip
  shows selected. Removing the chip deletes those words; deleting the words unselects the chip. No other UI.
- **Results** fill the space between the top of the screen and the chips, `LazyColumn(reverseLayout = true)`: the
  best match is the row **nearest the chips** (under the thumb) and the list grows upward. Rows are browser list
  rows (64) with meta = folder + size + date: `Pictures/WeiXin · 2.4 MB · Tue`. Matched characters in the name
  are weight 700 (not coloured).
  - Order: (1) "Open <path>" row when the query is a path (`Folder` badge, name = the path in `SzType.path`);
    (2) name/path matches (instant, every keystroke); (3) semantic matches appended ~100 ms after typing pauses,
    after a 1 dp divider and with the header "Related" (`labelMedium`, 40 tall) **above** them (in the reversed
    list, emit the header after the group's items). Instant rows already shown never reorder while the
    person is not typing.
  - Tap opens the file (or folder) in place; long-press enters selection mode with the normal action bar
    (which replaces chips + pill until it ends); "Show in folder" is in More.
  - No results: centred in the results area: "No files match “contract”" (`bodyLarge`), and when scoped, a
    `TextButton("Search everywhere")`.
- Before typing (empty query, focused): results area shows up to 6 recent searches (rows 48, `History` icon,
  long-press to remove) and nothing else.
- Tablet: same band at the bottom of the active pane, max width 640 centred; results replace that pane's content.
  Ctrl+F focuses it.

## 13. File operation progress

- While anything runs, a **progress capsule** sits right above the SearchBand / action bar (8 gap, centred,
  height 48, `full` corner, `surfaceContainerHigh`, padding 16): circular progress 20 dp (determinate, 2.5 dp
  stroke) + one line `bodyMedium`: "Copying 3 items to Pictures · 42 %". Several jobs: "2 operations · 42 %".
  Tap → **Operations sheet**.
- **Operations sheet** (bottom sheet; tablet: dialog 480): title "Operations". One block per job, 16 padding:
  - line 1: type badge 40 + "Copying 3 items" `bodyLarge` + trailing Pause (`Pause`/`PlayArrow`) and Cancel
    (`Close`) icon buttons;
  - line 2: "to Pictures" `SzType.meta`;
  - progress bar 4 tall (`primary` on `progressTrack`); Friends transfers use the Friends multi-colour bar
    (each route its colour, as in the other SZ apps);
  - line 3 (`SzType.meta`, tnum): `16.8 MB of 126 MB · 13 % · 1.6 MB/s · 1 min left` (same wording as Friends);
    the current file name `bodySmall` under it.
  - Finished jobs stay 10 s with `CheckCircle` in `success` and "Done", then leave.
- Finishing with no sheet open: capsule turns into a snackbar "Copied 3 items to Pictures" + `Show`.
- A job needing a choice (conflict) pauses; the capsule reads "Copying paused: 2 files already exist" and pulses
  once (opacity 1→0.6→1, 400 ms); tap opens the conflict dialog.
- Errors: capsule in `errorContainer`: "Couldn't copy 2 items" + tap → sheet with the reasons, Retry, Skip.
- Jobs > 2 s also post a foreground notification with the same text and Pause/Cancel actions.
- E-ink: circular progress replaced by the percentage text; numbers update at most once per second.

## 14. Left pane (Shenzhen Files places)

Phone: `ModalNavigationDrawer`, width `min(320, screenWidth − 56)`, opened by the Menu button or an edge swipe
from the left. Tablet (≥ 600 wide): permanent, 256 wide (600–839) or 280 (≥ 840), collapsible from the top bar's
leading `ViewSidebar` button or F9 (as in Nautilus). Background
`surfaceContainer`; the content to its right is `surface`, no divider line needed (the tone difference is the
edge; e-ink: 2 dp black line).

Content (`LazyColumn`, 12 top padding):

- Header 56: app name "SZ Files" `titleMedium` at 28 start (phone only; tablet shows nothing here).
- **Places** (no header): Recent (`Schedule`), Starred (`Star`), Home (`Home`, = internal storage root),
  Documents (`Description`), Downloads (`Download`, the unified view), Music (`MusicNote`), Pictures (`Image`),
  Videos (`Movie`), Trash (`Delete`). The plain Download folder is reached from Home, or from Downloads › "From:
  Download folder" filter.
- Item: 48 tall, 12 side margins, pill shape (`full`) when selected (`primaryContainer`), icon 20 at 16 start,
  16 gap, label `bodyMedium` (`labelLarge` weight 500 when selected). Pressed `surfaceContainerHighest`. Drop
  target while dragging files (highlight `primaryContainer`).
- Section header 36: `labelMedium` `onSurfaceVariant` at 28 start, 16 top padding: **Devices**, **Servers**,
  **Friends**.
- **Devices**: Internal storage (`PhoneAndroid` / `TabletAndroid`), each SD card (`SdCard`), USB drive (`Usb`),
  each mounted network location (`Lan`). Item 56: label + second line `bodySmall` "48 GB free of 256 GB" + a
  2 dp usage bar (`primary` on `progressTrack`, 70 % of the item width) under it. Trailing **Eject** icon button
  (`Eject`, 40 visual / 48 target) on removable and mounted ones. Tap Eject: icon becomes a 20 dp spinner; done
  → the row leaves with a snackbar "You can remove the USB drive"; when Android needs its own page, it opens it.
  Network: the same button disconnects (`LinkOff` is not used; Eject reads as "disconnect" here too).
- **Servers**: saved, not mounted servers (`Dns`, label = the name the person gave or the host). Then
  "Connect to server…" (`Add`).
- **Friends**: "Friends" (`People`, opens the Friends panel; trailing unread count `labelSmall` in a `primary` pill)
  then one row per friend who shares folders with the person: 24 dp avatar (1.5 dp `primary` ring) + "Mei's shared
  folders". Selected friend rows use `primaryContainer`, as every place does.
- Bottom (pinned, separated by a 1 dp divider): Settings (`Settings`).

## 15. Tabs

- A tab holds one view (or one split, § 16). The strip shows only when there are ≥ 2 tabs.
- Strip: `surfaceContainer` background, 36 (phone) / 40 (tablet) tall, under the top bar on phone; on tablet it
  sits above the top bar of the content area (Chrome-style), right of the left pane.
- Tab: `LazyRow` item, width = content, min 96, max 160 (phone) / 220 (tablet); 12 padding; leading 16 dp place
  icon; label `labelMedium` (phone) / `titleSmall` (tablet) 1 line ellipsized. **Active tab**: `surface`
  background with top corners 10 (it joins the content below), label `onSurface`. Inactive: transparent,
  `onSurfaceVariant`. Close ✕ (16 icon, 32 target) only on the active tab on phone; on hover or active on tablet.
- Trailing "+" (`Add`, 36) opens a new tab at Home. Long-press a tab: drag to reorder; release without moving →
  menu (Close, Close other tabs, Duplicate). Ctrl+T, Ctrl+W, Ctrl+Tab.
- Drop files on a tab: hover 600 ms switches to it; drop copies/moves there.

## 16. Split panes (mockup `tablet-split.png`)

- Toggle: Split view (overflow, path-bar folder menu, F3). Opens the second pane on the current folder.
- Direction: **side by side when the window is wider than tall, stacked when taller**. Re-evaluated on every
  resize/rotation/fold; the panes keep their folders.
- Each pane has its own top bar (PathBar + View toggle + overflow, no Menu button on the second) and its own
  selection; one SearchBand at the bottom acts on the **active pane**.
- **Active pane**: the last one touched. Marker: a 2 dp `activePane` line across the top edge of its top bar
  (3 dp black on e-ink). The inactive pane is not dimmed.
- Divider: 1 dp `outlineVariant`, with a centred grab handle 4 × 32 (`outline`, `full` corner) in a 24 dp-wide
  touch strip. Drag to resize; min pane 280 dp wide / 200 dp tall; snaps to 50 % within ±5 %; dragging past a
  minimum closes that pane (with a snackbar Undo). Double-tap the handle → 50 %.
- On a foldable with a vertical hinge (`FoldingFeature`, separating), the split sits on the hinge.
- Drag & drop between panes: drag lifts a stack (max 3 thumbnails, count badge `labelSmall` in `primary`
  circle 20); drop target folder rows highlight `primaryContainer`; drop = Move on the same volume, Copy across
  volumes (Nautilus rule); a snackbar says which, with Undo.
- Close the second pane: its overflow › Close pane, or F3.

## 17. Tablet layout (≥ 600 dp wide)

`Row`: left pane (256/280) | content. Content = tab strip (if ≥ 2 tabs) + one or two panes + SearchBand.
- Home lives in the content pane; the left pane is always visible (collapsible).
- Properties: side sheet 360 at the right of the content (pushes panes narrower when ≥ 1200, overlays below).
- Dialogs: centred, max width 560. Sheets: max width 640, centred.
- Mouse/keyboard: hover `surfaceContainerHighest` @ 60 % on rows; right-click = the More menu for the item under
  the cursor (selects it first); context menus anchored at the pointer. Shortcuts as in the spec.
- Medium width (600–839) in portrait: one pane by default; split stacks top/bottom.

## 18. Dialogs

**Conflict** (dialog; stacked buttons):

- Title: "Replace “IMG_2041.jpg”?" (folders: "Merge “Trip” with the folder already there?").
- Body: two compare rows, each 56: thumbnail/badge 40 + two lines: "Already in Pictures" `labelLarge` /
  `2.1 MB · 3 Dec, 14:02` meta; and "The one you're copying" / `2.4 MB · Today, 9:15`. The newer date is
  `onSurface` weight 500, the other `onSurfaceVariant`.
- When more conflicts are queued: checkbox row "Do the same for the other 4" (unchecked).
- Buttons, full width, stacked, 8 gaps: filled tonal **Keep both** (default; names the copy "IMG_2041 (2).jpg"),
  outlined **Replace** (folders: **Merge**), text **Skip**, text **Stop copying**.

**Properties** (phone: bottom sheet expanded; tablet: side sheet 360):

- Header: preview 96 (thumbnail or badge, `medium` corner) left, name `titleMedium` (2 lines, selectable) and kind
  `bodyMedium` ("JPEG image") right; Rename `Edit` icon button.
- Groups (`surfaceContainerLow`, `large` corner, 16 padding, rows 48 with label `bodyMedium` `onSurfaceVariant`
  left 112 wide, value `bodyMedium` `onSurface` right):
  1. Size (`2.4 MB (2,481,203 bytes)`; folders count live "1.2 GB · 3,412 items" with a 14 dp spinner until done),
     Where (`SzType.path`, tap opens the folder), Kind.
  2. Modified, Created, Opened (full dates `3 Dec 2026, 14:02`).
  3. Image: dimensions, camera, place (if EXIF). Audio/video: duration, resolution.
  4. Permissions: Owner/Others read/write switches where the storage supports it; else omitted.
  5. Checksums: row "Show checksums" → computes MD5, SHA-1, SHA-256 (`SzType.path`, each with a Copy icon).
  6. Open with: current default app icon + name, `TextButton("Change")`.

**Connect to server** (phone: full-screen dialog; tablet: dialog 560):

- Top bar: Close, title "Connect to server", trailing `TextButton("Connect")` (enabled when the address parses).
- Field "Server address" (`SzType.path`, outlined, placeholder "sftp://nas.local or smb://192.168.1.5/share").
- Type chips below it, single select: SFTP, SMB, WebDAV, FTP, Nextcloud — chosen from the address prefix as the
  person types; tapping one rewrites the prefix.
- Fields appear by type: Username; Password (or "Use a key file" `TextButton` for SFTP → file picker); Nextcloud
  shows only the address and a filled "Sign in with Nextcloud" (opens Nextcloud's login page).
- Switch "Remember this server" (on). Field "Name" (optional, placeholder = host).
- Below, "Recent servers": rows 56 to refill the form.
- First SFTP connection: dialog "Is this nas.local?", body "Check that this fingerprint matches the one your
  server shows. You'll only be asked again if it changes." + fingerprint in `SzType.path`; buttons Cancel /
  filled "Trust and connect". Changed key: same dialog with `error` title "nas.local's key has changed" and
  only outlined "Connect anyway" + filled "Cancel".
- Failures inline under the address field in `error` `bodySmall`: "Wrong username or password", "Can't reach
  nas.local".

**Batch rename** (sheet): segmented `Pattern | Find and replace`; live preview list (old → new, 48 rows, changed
part in `primary`); filled "Rename 12 items".

## 19. AI access approval sheet (mockup `phone-approval.png`)

The most important dialog in the app: it must be impossible to mistake and impossible to trick.

- Form: phone `ModalBottomSheet`, **not dismissable by drag or scrim tap** (`sheetGesturesEnabled = false`,
  `confirmValueChange` blocks Hidden, `dragHandle = null`, 28 top padding); back = Deny. Tablet: dialog 480. Shown over anything in the app; when the
  app is in the background, a high-priority notification "Claude Code wants to use your files" opens it.
- Anti-tapjacking: the window sets `setHideOverlayWindows(true)` (API 31+) and every button
  `filterTouchesWhenObscured = true`. **Allow is disabled for 1 s** after the sheet is fully shown (its label
  shows a 1 s left-to-right fill in `primary` @ 30 %, then becomes the normal filled button). The sheet never
  places Allow where the previous screen had a button (Allow is the right button of the bottom row; nothing
  else in the app has a primary button in that spot at that moment).
- Layout (24 padding, `dialog` background, top corners 28):
  1. **Who**: 56 circle (`primaryContainer`) with the agent glyph (`SmartToy` 28) or the app icon for on-device
     apps; to the right: title `titleLarge` "**Claude Code** wants to use your files" (agent name weight 700);
     under it `bodyMedium` `onSurfaceVariant` how it connects, one of:
     "From a computer connected by USB" · "From a device on this Wi-Fi (MacBook-Pro, 192.168.1.20)" ·
     "From the internet, through claude.ai" · "From an app on this phone: Tasker (com.joaomgcd.taskerm)".
     When the name comes only from the agent (not checked), add a second line: "The name is the one it gave."
  2. **What it asks** (group, `surfaceContainerLow`, `large` corner): one 56 row per permission, icon 24 + text:
     - `Visibility` "See files" + `bodySmall` where: "All your files" or the folder list ("Downloads, Documents").
     - `Edit` in `caution` "Change files" + "Create, rename, move and put in Trash". (Shown only when asked.)
     - `Send` in `primary` "Send files to friends". (Only when asked.)
     - Never-asked permissions are not listed.
  3. **Your choice of scope** (only when write was asked): segmented button full width
     `See only | See and change` (initial = what was asked). Under it a `TextButton("Choose folders")` opening a
     folder checklist; the "See files" row updates live.
  4. **How long**: segmented `This time | Until I remove it` (default **This time** = until the agent
     disconnects or 1 hour, whichever first). `bodySmall` under it: "You can remove it any time in Settings › AI
     access."
  5. **Buttons**: one row, two **equal-width** buttons, 8 gap, 48 tall: left `OutlinedButton("Deny")`, right
     filled `Button("Allow")`. When "change" or "All your files" is granted, Allow asks for the screen lock
     (`BiometricPrompt` with `DEVICE_CREDENTIAL`); line under the buttons `bodySmall`: "You'll confirm with your
     screen lock."
- No answer in 2 minutes → denied; the sheet closes with snackbar "Claude Code wasn't allowed".
- After Allow: snackbar "Claude Code can now see your files" (or "see and change") + `Show` (opens its page in
  Settings › AI access). While any agent is connected, a persistent notification "Claude Code is using your
  files" with Disconnect.
- Settings › AI access: row per agent (avatar 40, name, `meta` "See and change · Downloads · used 2 min ago"),
  tap → page with scope (editable), activity log (rows: time, action, path), filled-error "Remove access".
- E-ink: the sheet has a 2 dp black border, Allow is black filled, Deny 2 dp black outlined; the 1 s delay is shown
  as the text "Allow (1)" → "Allow" (no fill animation).

## 20. Friends sharing dialog (share a folder)

Phone bottom sheet; tablet dialog 480. Opened from a folder's More › Share with friends, or Downloads' overflow.

- Title `titleLarge` "Share “Trip 2026” with friends"; under it the path `SzType.path` `onSurfaceVariant`.
- "Who can open it" (`titleMedium`): list of friends, rows 56: avatar 40 (`primary` ring when already shared), name
  `bodyLarge`, last seen `bodySmall`, trailing checkbox. Own devices listed first under "Your devices".
- "They can" (`titleMedium`): segmented `Look and copy | Also add files` (default **Look and copy**).
- `bodySmall` `onSurfaceVariant`: "Includes everything inside it. You can stop sharing in Settings › Shared with
  friends."
- Buttons: `TextButton("Cancel")`, filled `primary` `Button("Share")` (disabled until someone is
  checked).
- Already-shared folders show a 14 dp `People` mark in `primary` after the meta text in lists, and the sheet opens with
  their current friends checked plus a text button "Stop sharing" in `error`.

## 21. Share / send sheet (from the action bar)

- Title "Send 3 items" `titleMedium`.
- Row 1 "Friends and your devices": horizontal row of 64 avatars (`primary` ring if online) + name `labelMedium` under,
  2 lines max; own devices first ("Your MacBook"). Tap → sends at once; the operation shows in the progress
  capsule with Friends' multi-colour bar.
- Row 2: "Other apps" `ListItem` (`Share` icon) → Android sharesheet. Nothing else.

## 22. Empty states

Centred in the free space, max width 320: icon 48 (`onSurfaceVariant` @ 60 %), 16 gap, title `bodyLarge`
`onSurface`, optional one-line body `bodyMedium` `onSurfaceVariant`, optional one `TextButton`.

| Where | Title | Body / button |
|---|---|---|
| Empty folder | "This folder is empty" | — |
| Trash | "Trash is empty" | — |
| Starred | "Nothing starred yet" | "Long-press a file or folder, then More › Star." |
| Downloads (fresh phone) | "No downloads yet" | "Files you download from any app show up here." |
| Search | "No files match “x”" | button "Search everywhere" when scoped |
| Server unreachable | "Can't reach nas.local" | button "Try again" |
| Friend's shared folders, friend offline | "Mei is offline" | "Her shared folders open when she's back online." |

## 23. First run: all-files access

One screen, no top bar, `background`, content centred vertically with 24 side padding, max width 480:

- App icon 64, 24 gap.
- Title `headlineSmall` (24/32, 400): "Let SZ Files see your files".
- Body `bodyLarge` `onSurfaceVariant`: "To find, preview and organise everything on this phone, Android needs your
  permission. On the next screen, turn on **Allow access to manage all files**."
- 24 gap, three rows (icon 24 `primary` + `bodyMedium`), 40 tall each:
  `Bolt` "Find any file as you type" · `Download` "Downloads from every app in one place" · `Lock` "Nothing
  leaves this phone unless you send it".
- Bottom (pinned, 24 padding): filled full-width `Button("Continue")` → system page
  `ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION`. On return with access granted, go straight to Home (no
  "Success" screen). Without access: the same screen with the body replaced by "SZ Files can't show your files
  until access is on." and the button stays.
- E-ink first run picks the E-ink theme before this screen is drawn.

## 24. Motion

Short and only where it explains something. All durations × the system animator scale; **all 0 on e-ink** and
when "Remove animations" is on.

| What | Spec |
|---|---|
| Open folder (forward) / back | shared axis X: 24 dp slide + fade, 180 ms enter (`EmphasizedDecelerate`), 120 ms exit (`EmphasizedAccelerate`); predictive back drives it |
| List first render | none; rows appear instantly |
| Rows added/removed by an operation | `Modifier.animateItem()` 150 ms fade + placement |
| Thumbnail arrives | crossfade 120 ms |
| Selection enter/exit | top bar and action bar crossfade 120 ms; tile inset 120 ms |
| Sheets / dialogs | M3 defaults (sheet 250 ms, dialog fade+scale 150 ms) |
| Search focus | band rides the keyboard with the IME inset animation (no extra animation); chips fade in 100 ms |
| Snackbar, capsule | slide up 8 dp + fade 150 ms |
| Split divider snap | spring (`dampingRatio 1`, `stiffness Medium`) |
| Ripple | standard M3 ripple; e-ink: `indication = null`, pressed state shown as a 2 dp black border |

Never: animated placeholders, bouncing, parallax, staggered list entrances, spinning logos.

## 25. E-ink mode (Boox and similar)

All the E-ink columns above, plus:

- Pure black on white; no grey fills between 20 % and 80 %. Hierarchy by weight, size and 1–2 dp borders.
- Selected rows/items/chips: **inverted** (black fill, white text and icons).
- Lists scroll **by page**: volume keys and a two-finger tap move by one screen minus one row; fling is allowed
  but no overscroll glow/stretch (`LocalOverscrollFactory provides null`).
- Thumbnails stay (colour Kaleido panels show them muted); type badges become outlined.
- Progress: text percentages updated ≤ 1 Hz; no spinners (use "…" static text).
- Dividers 1 dp black between list rows (dividers help on e-ink, unlike on LCD).

## 26. Accessibility

- Contrast: text ≥ 4.5:1 on its background in light and dark (checked: `onSurfaceVariant` on
  `surfaceContainer` 5.4:1 light / 5.6:1 dark, on `dialog` 5.0:1 dark; `primary` on `surface` 4.8:1 light,
  on `dialog` 4.8:1 dark; `caution` on `surfaceContainerLow` 4.7:1); icons and borders that carry meaning ≥ 3:1.
- Touch targets ≥ 48 dp; adjacent targets' centres ≥ 48 dp apart (action-bar slots are ≥ 72 wide on phones).
- Font scale to 200 %: no fixed heights on text containers (`heightIn(min = …)`); list rows grow; tiles keep
  their preview size and let names wrap to 2 lines; home rows grow; the action bar drops labels above 1.5× and
  keeps icons with content descriptions; chips stay one scrollable row.
- TalkBack: each row is one node: "IMG_2041.jpg, image, 2.4 MB, modified today 9:41, starred"; selection state
  via `selected` semantics; custom actions on rows: Select, Star, Rename, Share, Properties. Tiles the same.
  The approval sheet: title is a heading, Allow is announced "disabled" for its first second, permissions are a
  list. The progress capsule is a polite live region updated at most every 5 s.
- Keyboard: every action reachable by Tab/arrow keys on tablets; focus ring 2 dp `primary`, inset 2, following
  the element's shape.
- Never rely on colour alone: type badges have glyphs, caution permissions have their own icon and words,
  Friends items have the `People` mark or avatars.
- Respect "Remove animations", bold text and high contrast text (→ `contrastDark` / heavier weights).
