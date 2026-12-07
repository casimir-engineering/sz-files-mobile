# Index and search (`:index`)

Every local file in a database and in memory, so search answers on each keystroke; the Unified Download,
Recent, Most used folders and Favorites rows; search with filters typed as words; search by meaning.

## How it works

| Piece | File | What it does |
|---|---|---|
| Database | `IndexDb.kt` | SQLite through `androidx.sqlite:sqlite-bundled` (own SQLite with FTS5 + trigram). Tables `files`, `fts` (contentless trigram: document text and photo places), `vec` (int8 vectors), `usage` (frecency), `meta`. One writer and one reader connection, WAL capped at 4 MB. |
| Name index | `NameIndex.kt` | Columnar arrays of every entry (folded name chars, folder id, times, size, type, flags, source, volume, boost). Lock-free readers; scan split over up to 3 threads; top-k heap. |
| Indexer | `Indexer.kt` | One low-priority background thread. Order: load DB into memory → MediaStore bootstrap (first run) → full `java.nio` walk (skips `Android/data`, `Android/obb`, trash, thumbnails) → document text and EXIF → vectors. Pauses while Battery Saver is on. |
| Live updates | `Watchers.kt`, `RescanWorker.kt` | MediaStore ContentObserver (generation-based sync), FileObservers on download folders, camera, documents and the 16 most used folders; full walk every 12 h while charging (WorkManager). |
| Text | `TextExtract.kt`, `Content.kt` | txt/md/code (UTF-8, UTF-16, GB18030), docx/xlsx/pptx/odf XML, a small PDF text reader (Flate/ASCII85/ASCIIHex, object streams, ToUnicode CMaps). First 6000 characters. EXIF date taken and place (Geocoder, cached per ~10 km). |
| Sources | `Sources.kt` | Known download folders per app + MediaStore `OWNER_PACKAGE_NAME`. |
| Words → filters | `QueryParser.kt` (implements core `QueryInterpreter`) | en/zh/fr: types, extensions, apps, dates, months, years, sizes, starred, SD card/USB. Returns the leftover text and spans for chip highlighting. |
| Search | `IndexSearch.kt` | Emits (1) names at once, (2) text inside documents, (3) related by meaning ~100 ms after typing pauses (`sourceId = "index.related"`, lower scores). |
| Rows and providers | `Providers.kt`, `ui/HomeRows.kt` | `unified:///` (per-app subfolders; every download, the newest 500 first, then the rest), `recent:///`, home rows. |

## Search by meaning

Model: `ibm-granite/granite-embedding-107m-multilingual`, exported to ONNX with CLS pooling + L2 norm inside the
graph, dynamically quantised to int8. 384 dimensions. Inputs `input_ids`, `attention_mask` (int64); output
`embedding`. Tokenizer: SentencePiece Unigram (XLM-R vocabulary) reimplemented in `semantic/Tokenizer.kt`; no
query/passage prefixes. Picked over granite-97m-r2, paraphrase-multilingual-MiniLM and multilingual-e5-small on a
file-name retrieval test in en/zh/fr (MAP 0.838 vs 0.788 / 0.744 / 0.691).

Too big for the APK, so it downloads once on an unmetered network and is checked by SHA-256:

```
https://github.com/casimir-engineering/sz-files-mobile/releases/download/model-granite107m-v1/vocab.bin
  4081365 bytes  sha256 1b8bdceeb83ed70e569aa8045dbe446e0b60344682ad710f3380de07c0256ba8
https://github.com/casimir-engineering/sz-files-mobile/releases/download/model-granite107m-v1/embed.onnx
  107232985 bytes  sha256 b05e4842a0d9137f1003bb76195770b44b3607841a971da5d1bc4e887d167dce
```

Runtime: `com.microsoft.onnxruntime:onnxruntime-android:1.23.2` (1.32 crashes with SIGILL on the emulator and
adds a telemetry startup provider). Vectors: name + folder + first 200 characters of text, files only, most used
and newest first. Search is a brute-force int8 dot product over all vectors.

## Download sources

Paths are relative to the volume root and matched case-insensitively. Anything under `Download/` counts; its app
comes from the folder or from `OWNER_PACKAGE_NAME`. Shenzhen Friends is known only by path: `:friends` subscribes to
the core's `received` view and appends every received file's path to `files/friends-received.txt`
(`ReceivedLog.kt`); the index reads it (`FriendsReceived.kt`) and re-classifies new paths. Files our own apps own
(`com.intuition.*`: what SZ Files saves or copies) get no source from the owner.

Checked against current app documentation and user reports (2025–2026): WhatsApp (`Android/media/com.whatsapp/WhatsApp/Media/…`,
`Sent` and `Private` excluded), Telegram (`Download/Telegram`, `Pictures/Telegram`, …), Signal, Bluetooth,
Quick Share, LocalSend, browsers (system download manager → `Download/`). Likely but not confirmed on a device:
WeChat (`Download/WeiXin`, `Pictures/WeiXin`), QQ (`Tencent/QQfile_recv`), DingTalk, Feishu/Lark, Quark, UC,
Baidu Netdisk, Thunder, Xiaomi Share.

## Numbers (emulator-5600, arm64, 4 cores)

- 200,000 synthetic names: name scan 5–7 ms, whole first result (scan + loading 200 rows) 8 ms median, 13 ms
  with word filters. Memory: ~16–30 MB of heap for the in-memory index.
- Seeded phone (62 entries): load 13 ms, walk ~0.5 s, MediaStore bootstrap 44 ms.
- APK: ONNX Runtime 19.4 MB + SQLite 1.3 MB per ABI for arm64 (85 MB for all four ABIs).

## What the app shell needs to do

- Upload the two model files to the release tag above.
- Call `Usage.opened(path, isDir)` (core `usage/Usage.kt`) whenever a folder or file is opened; Most used folders
  and Recent rank by it.
- Use `QueryInterpreters.current` to highlight words that became filters, and show hits with
  `sourceId == "index.related"` under a "Related" header.
- Hide a home section's header while its row is empty; title the Unified Download section from `HomeSection.title`.
- Ask for `ACCESS_MEDIA_LOCATION` with storage access so photo places can be read.
- Release builds: `abiFilters += "arm64-v8a"` (or split APKs) to keep ONNX Runtime to one ABI.
