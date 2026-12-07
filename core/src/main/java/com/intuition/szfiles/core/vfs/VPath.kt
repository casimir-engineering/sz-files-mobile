package com.intuition.szfiles.core.vfs

/**
 * The URI schemes [VPath] knows. A provider registers for one or more of them in [Vfs].
 *
 * Authority conventions (what goes between `://` and the path):
 * - [FILE]: empty. `file:///storage/emulated/0/Download`
 * - [UNIFIED], [TRASH], [RECENT], [STARRED]: empty. Virtual folders; `unified:///` is the Unified Download root.
 * - [SFTP], [FTP], [FTPS], [WEBDAV], [DAVS], [SMB]: `user@host:port` (user and port optional). Never a password.
 * - [SAF]: the tree URI of a document provider grant, percent-encoded once (`Uri.encode(treeUri.toString())`).
 * - [FRIENDS]: the friend's id (stable, not their display name).
 * - [SEARCH]: empty; the query is in [VPath.query], e.g. `search:///?q=pdf%20wechat`.
 */
object Schemes {
    const val FILE = "file"
    const val UNIFIED = "unified"
    const val SFTP = "sftp"
    const val FTP = "ftp"
    const val FTPS = "ftps"
    const val WEBDAV = "webdav"
    const val DAVS = "davs"
    const val SMB = "smb"
    const val SAF = "saf"
    const val FRIENDS = "friends"
    const val TRASH = "trash"
    const val RECENT = "recent"
    const val STARRED = "starred"
    const val SEARCH = "search"

    val ALL = setOf(FILE, UNIFIED, SFTP, FTP, FTPS, WEBDAV, DAVS, SMB, SAF, FRIENDS, TRASH, RECENT, STARRED, SEARCH)

    /** Schemes whose files live on another machine (slow, may need sign-in, may go away). */
    val REMOTE = setOf(SFTP, FTP, FTPS, WEBDAV, DAVS, SMB, SAF, FRIENDS)
}

/**
 * A location in the virtual file system: `scheme://authority/path?query`.
 *
 * - [scheme] is lower-case, one of [Schemes] (others are allowed for future providers).
 * - [path] is always absolute, `/`-separated, normalised (no `.`/`..`, no empty segments, no trailing `/` except the
 *   root `/`) and *not* percent-encoded: `"/Download/My file #1.pdf"`.
 * - [query] is the raw, still percent-encoded query string without `?` (only used by virtual schemes like search).
 *
 * [toString] gives the canonical string form (path characters `%`, `?`, `#` percent-encoded) and [parse] reads it
 * back exactly; use these to store paths in settings and databases. For people, show [displayPath].
 */
data class VPath(
    val scheme: String,
    val authority: String = "",
    val path: String = "/",
    val query: String = "",
) : Comparable<VPath> {

    init {
        require(scheme.isNotEmpty() && scheme == scheme.lowercase()) { "scheme must be lower-case: $scheme" }
        require(path.startsWith("/")) { "path must be absolute: $path" }
    }

    /** Last path segment; empty for a root. */
    val name: String get() = if (isRoot) "" else path.substring(path.lastIndexOf('/') + 1)

    /** Extension of [name] without the dot, lower-case; empty if none (".bashrc" has none). */
    val extension: String
        get() {
            val n = name
            val dot = n.lastIndexOf('.')
            return if (dot <= 0 || dot == n.length - 1) "" else n.substring(dot + 1).lowercase()
        }

    val isRoot: Boolean get() = path == "/"

    /** The folder containing this one, or null at a root. */
    val parent: VPath?
        get() {
            if (isRoot) return null
            val i = path.lastIndexOf('/')
            return copy(path = if (i == 0) "/" else path.substring(0, i), query = "")
        }

    /** The root of the same scheme and authority (e.g. the top of a server). */
    val root: VPath get() = VPath(scheme, authority, "/")

    /** Path segments, without the root: "/a/b" -> ["a", "b"]. */
    val segments: List<String> get() = if (isRoot) emptyList() else path.substring(1).split('/')

    /** A child or descendant: `resolve("a")`, `resolve("a/b")`. A leading `/` is ignored; `..` goes up. */
    fun resolve(relative: String): VPath =
        if (relative.isEmpty()) this else copy(path = normalize("$path/$relative"), query = "")

    /** Same location with another name (for rename/keep-both). */
    fun withName(newName: String): VPath {
        require(!isRoot && newName.isNotEmpty() && '/' !in newName) { "bad name: $newName" }
        return parent!!.resolve(newName)
    }

    /** True if [other] is this path or inside it (same scheme and authority). */
    fun contains(other: VPath): Boolean =
        scheme == other.scheme && authority == other.authority &&
            (isRoot || other.path == path || other.path.startsWith("$path/"))

    /** True if both paths are served by the same provider instance's namespace (same scheme and authority). */
    fun sameVolume(other: VPath): Boolean = scheme == other.scheme && authority == other.authority

    /** Plain local path for `file:` paths (`/storage/emulated/0/x`), null for every other scheme. */
    val localPath: String? get() = if (scheme == Schemes.FILE) path else null

    /** Human-readable form: the bare path for local files, `scheme://authority/path` otherwise. */
    val displayPath: String
        get() = when (scheme) {
            Schemes.FILE -> path
            else -> "$scheme://$authority$path"
        }

    override fun toString(): String = buildString {
        append(scheme).append("://").append(authority).append(encodePath(path))
        if (query.isNotEmpty()) append('?').append(query)
    }

    override fun compareTo(other: VPath): Int = toString().compareTo(other.toString())

    companion object {
        /** `file:` path for a local absolute path such as `/storage/emulated/0/DCIM`. */
        fun file(localPath: String): VPath = VPath(Schemes.FILE, "", normalize(localPath))

        /** `file:` path for a [java.io.File]. */
        fun file(f: java.io.File): VPath = file(f.absolutePath)

        /**
         * Reads a canonical string ([VPath.toString]) or any `scheme://authority/path` URI. A bare absolute path
         * (`/sdcard/DCIM`) becomes a `file:` path. Returns null if [s] is neither.
         * For text a person typed (with `~`, relative paths...) use [Vfs.parseUserInput].
         */
        fun parse(s: String): VPath? {
            val t = s.trim()
            if (t.startsWith("/")) return file(decodePath(t))
            val sep = t.indexOf("://")
            if (sep <= 0) return null
            val scheme = t.substring(0, sep).lowercase()
            if (!scheme.all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' }) return null
            var rest = t.substring(sep + 3)
            var query = ""
            val q = rest.indexOf('?')
            if (q >= 0) { query = rest.substring(q + 1); rest = rest.substring(0, q) }
            val slash = rest.indexOf('/')
            val authority = if (slash < 0) rest else rest.substring(0, slash)
            val path = if (slash < 0) "/" else decodePath(rest.substring(slash))
            return VPath(scheme, authority, normalize(path), query)
        }

        /** Normalises a `/`-separated path: absolute, no empty/`.` segments, `..` resolved, no trailing slash. */
        fun normalize(p: String): String {
            val out = ArrayList<String>()
            for (seg in p.split('/')) {
                when (seg) {
                    "", "." -> {}
                    ".." -> if (out.isNotEmpty()) out.removeAt(out.size - 1)
                    else -> out.add(seg)
                }
            }
            return if (out.isEmpty()) "/" else out.joinToString("/", prefix = "/")
        }

        private fun encodePath(p: String): String {
            if (p.none { it == '%' || it == '?' || it == '#' }) return p
            return buildString {
                for (c in p) when (c) {
                    '%' -> append("%25"); '?' -> append("%3F"); '#' -> append("%23")
                    else -> append(c)
                }
            }
        }

        private fun decodePath(p: String): String {
            if ('%' !in p) return p
            val bytes = java.io.ByteArrayOutputStream()
            var i = 0
            while (i < p.length) {
                val c = p[i]
                if (c == '%' && i + 2 < p.length && p[i + 1].isHex() && p[i + 2].isHex()) {
                    bytes.write(p.substring(i + 1, i + 3).toInt(16)); i += 3
                } else {
                    bytes.write(c.toString().toByteArray(Charsets.UTF_8)); i++
                }
            }
            return bytes.toString("UTF-8")
        }

        private fun Char.isHex() = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
    }
}
