package com.intuition.szfiles.core.vfs

/**
 * One file or folder as a provider lists it. Immutable; providers fill what they know cheaply and leave the rest at
 * the defaults (unknown size = -1, unknown time = 0). Equality is by value, so lists diff well in Compose.
 *
 * @property path where it is; [name] defaults to its last segment (a provider may give a nicer one, e.g. a volume label).
 * @property size bytes; -1 for folders and when unknown.
 * @property mtime last modified, epoch milliseconds; 0 when unknown.
 * @property mime MIME type from the extension (or the server); null when unknown and for folders.
 * @property hidden shown only when "Show hidden files" is on (dot-files on Unix-like providers).
 * @property sourceApp package name of the app that put this file here (Unified Download), e.g. "com.tencent.mm".
 * @property thumbnailKey stable key for the thumbnail cache; null = derive one from path + mtime + size.
 * @property childCount number of entries in a folder when the provider gets it for free, else -1.
 * @property extras provider-specific facts (e.g. "owner", "permissions", "symlinkTarget", "friend"). Keys are
 *   lower camel case; values are strings so the map stays cheap to copy and store.
 */
data class FileEntry(
    val path: VPath,
    val isDir: Boolean,
    val name: String = path.name,
    val size: Long = -1,
    val mtime: Long = 0,
    val mime: String? = null,
    val hidden: Boolean = name.startsWith("."),
    val isSymlink: Boolean = false,
    val sourceApp: String? = null,
    val thumbnailKey: String? = null,
    val childCount: Int = -1,
    val extras: Map<String, String> = emptyMap(),
) {
    val extension: String get() = path.extension

    /** Key for caches: [thumbnailKey] if set, else derived from what changes when the content changes. */
    val cacheKey: String get() = thumbnailKey ?: "$path|$mtime|$size"
}

/** A named place people go to: a storage volume, a server, a friend's shared folder, a virtual folder. */
data class Location(
    /** Stable id, e.g. "volume:primary", "server:3", "friend:abc/photos". */
    val id: String,
    /** What people see, e.g. "Internal storage", "SD card", "NAS", "Ana's photos". */
    val label: String,
    val root: VPath,
    val kind: Kind,
    /** True if it can be ejected/unmounted/disconnected (the left pane then shows an Eject button). */
    val removable: Boolean = false,
    /** Bytes; -1 when unknown. */
    val totalBytes: Long = -1,
    val freeBytes: Long = -1,
) {
    enum class Kind { INTERNAL, SD_CARD, USB, NETWORK, CLOUD, FRIEND, VIRTUAL }
}
