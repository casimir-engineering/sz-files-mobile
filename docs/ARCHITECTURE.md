# SZ Files architecture

Kotlin, Jetpack Compose, Material 3, coroutines + Flow, no DI framework. Gradle with Kotlin DSL and a version catalog
(`gradle/libs.versions.toml`); configuration cache and build cache are on.

## Modules

| Module | Package | What lives there |
|---|---|---|
| `:core` | `com.intuition.szfiles.core` | The contracts below. Exposes Compose, Material 3 (with extended icons), coroutines, DataStore and core-ktx to every module (`api`). |
| `:app` | `com.intuition.szfiles` | `SzFilesApp`, `MainActivity`, theme, shell (navigation, left pane, home, browser, search, settings), first-run screen, `SimpleFileOps`. Renders what features register; never names a feature in code. |
| `:local` | `com.intuition.szfiles.local` | `LocalProvider` (`file:` via java.nio), storage volumes, left pane Places/Devices. |
| `:index` `:remote` `:friends` `:agents` | `com.intuition.szfiles.<module>` | One `Feature` object each, registered and empty, ready to fill. |
| `:updates` | `com.intuition.updates` | The SZ updater, byte-identical to SZ Cast's. Never edit: `release.sh` checks its fingerprint against `updater-tested.sha256`. |

Each workstream edits only its own module. A library only one module needs goes in that module's `build.gradle.kts`
with full coordinates; the shared catalog holds what several modules use. `:app` already depends on every module.

## Contracts (`core/src/main/java/com/intuition/szfiles/core/`)

- `vfs/VPath.kt`: `VPath(scheme, authority, path, query)`, `Schemes` (file, unified, sftp, ftp, ftps, webdav, davs,
  smb, saf, friends, trash, recent, starred, search) with the authority convention for each. `toString()`/`parse()`
  round-trip; show people `displayPath`.
- `vfs/FileEntry.kt`: `FileEntry` (name, path, isDir, size, mtime, mime, hidden, sourceApp, thumbnailKey, extras...)
  and `Location` (a volume, server, friend share or virtual folder people can go to).
- `vfs/VfsProvider.kt`: the provider interface (`list` as a Flow of batches, `stat`, `openRead`/`openWrite`, `mkdir`,
  `delete`, `rename`, `move`/`copy` within the provider, `changes`), `Capabilities`, `VfsException` subclasses.
  Unsupported operations have throwing defaults, so a read-only provider implements three functions.
- `vfs/Vfs.kt`: registry by scheme, `parseUserInput` for typed paths (`/sdcard/DCIM`, `~/Download`,
  `Download/WeiXin`, `sftp://host/dir`), `publishLocations`/`locations`.
- `ops/FileOps.kt`: the job queue (copy, move, rename, batch rename, new folder, trash, restore, delete, compress,
  extract) with progress `StateFlow`, pause/resume/cancel, conflict handler, undo. Everything that changes files
  for the person (UI, agents, Friends) goes through `AppGraph.fileOps`.
- `settings/SettingsStore.kt`: typed `Setting<T>` keys over one DataStore; module settings are prefixed
  (`"index.semantic"`). `CoreSettings` holds the shared ones. Secrets never go here.
- `feature/Feature.kt`: `Feature` and what it can contribute: `HomeSection` (standard ids in `HomeSlots`),
  `LeftPaneSection`/`PlaceItem`, `SettingsPage`, `SearchSource`, `FileAction`, `BackgroundService`, `FeatureScreen`,
  `Overlay`; plus `Navigator` (via `LocalNavigator`) for moving around.
- `AppGraph.kt`: the singletons (`context`, `scope`, `vfs`, `features`, `settings`, `fileOps`).

## How a feature registers

1. An `object XFeature : Feature` in the module, with `id` = the module name.
2. In the module's `src/main/AndroidManifest.xml`:
   `<application><meta-data android:name="com.intuition.szfiles.x.XFeature" android:value="szfiles.feature"/></application>`
3. At start-up `SzFilesApp` calls `AppGraph.loadFeatures()`: every feature in the merged manifest is created and its
   `onStart(app)` runs on the main thread (register providers, publish locations, launch work in `app.scope`; keep it
   short). Contributions are read when the shell first draws; `services()` start after the first frame.

R8 keeps every `Feature` implementation (`core/consumer-rules.pro`).

## Build and install

`./gradlew` finds the JDK (`/opt/homebrew/opt/openjdk@17`) and the SDK (`~/Library/Android/sdk`) on its own on this
Mac; elsewhere set `JAVA_HOME` and `ANDROID_HOME`.

```sh
./gradlew :app:assembleDebug -PidSuffix=<name>     # com.intuition.szfiles.<name>, label "SZ Files <name>"
adb=~/Library/Android/sdk/platform-tools/adb
$adb -s emulator-5600 install -r app/build/outputs/apk/debug/app-debug.apk
$adb -s emulator-5600 shell appops set --uid com.intuition.szfiles.<name> MANAGE_EXTERNAL_STORAGE allow
$adb -s emulator-5600 shell am start -n com.intuition.szfiles.<name>/com.intuition.szfiles.MainActivity
```

Without `-PidSuffix` the package is `com.intuition.szfiles`, label "SZ Files". Debug and release are both signed with
`~/.android/debug.keystore`, the key SZ Cast and SZ Tunnel use. Suffixed builds skip the daily update check.

Release: `./release.sh <version>` (dry run) builds `dist/<version>/SZFiles.apk` + `SHA256SUMS.txt` from the release
variant after checking `release-notes/<version>.md`, the updater fingerprint and the signing certificate;
`--publish` also commits, pushes and creates GitHub release `v<version>` on `casimir-engineering/sz-files-mobile`.
The version lives in `gradle.properties` (`szfilesVersionName`, `szfilesVersionCode`).
