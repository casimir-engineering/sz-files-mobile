package com.intuition.szfiles.index

import android.webkit.MimeTypeMap
import com.intuition.szfiles.core.feature.FileType

/** File kinds from extensions, and which files have text worth indexing. */
internal object Kinds {
    private val image = setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp", "tif", "tiff", "avif", "dng", "raw", "cr2", "nef", "arw", "svg", "ico")
    private val video = setOf("mp4", "mkv", "mov", "avi", "webm", "3gp", "m4v", "wmv", "flv", "ts", "mpg", "mpeg")
    private val audio = setOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "amr", "wma", "mid", "midi", "ape")
    private val document = setOf(
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "rtf", "txt", "md", "markdown",
        "csv", "tsv", "epub", "pages", "numbers", "key", "wps", "et", "dps", "ofd", "html", "htm", "json", "xml",
        "log", "tex", "mobi", "azw3", "djvu", "xps",
    )
    private val archive = setOf("zip", "7z", "rar", "tar", "gz", "tgz", "bz2", "xz", "zst", "lz4", "iso", "cab", "lzma")
    private val apk = setOf("apk", "apks", "xapk", "apkm", "aab")

    /** Plain-text formats read as they are. */
    val plainText = setOf(
        "txt", "md", "markdown", "csv", "tsv", "log", "json", "xml", "html", "htm", "tex", "ini", "conf", "cfg",
        "yaml", "yml", "toml", "properties", "srt", "vtt", "lrc", "rtf",
        "kt", "kts", "java", "c", "h", "cc", "cpp", "hpp", "py", "js", "ts", "tsx", "jsx", "rs", "go", "swift", "m",
        "rb", "php", "sh", "bat", "ps1", "sql", "css", "scss", "gradle", "lua", "dart", "cs", "vue", "svelte",
    )
    val office = setOf("docx", "xlsx", "pptx", "odt", "ods", "odp")
    val exif = setOf("jpg", "jpeg", "heic", "heif", "webp", "dng", "png")

    fun typeOf(ext: String, isDir: Boolean): FileType = when {
        isDir -> FileType.FOLDER
        ext in image -> FileType.IMAGE
        ext in video -> FileType.VIDEO
        ext in audio -> FileType.AUDIO
        ext in document || ext in plainText -> FileType.DOCUMENT
        ext in archive -> FileType.ARCHIVE
        ext in apk -> FileType.APK
        else -> FileType.OTHER
    }

    fun hasText(ext: String) = ext in plainText || ext in office || ext == "pdf"

    fun mimeOf(ext: String): String? =
        if (ext.isEmpty()) null else MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: when (ext) {
            "md", "markdown" -> "text/markdown"
            "kt", "kts", "rs", "go", "py", "ts" -> "text/plain"
            "heic" -> "image/heic"
            "apks", "xapk", "apkm" -> "application/octet-stream"
            else -> null
        }

    fun ext(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot <= 0 || dot == name.length - 1) "" else name.substring(dot + 1).lowercase()
    }
}
