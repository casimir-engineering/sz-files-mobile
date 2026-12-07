package com.intuition.szfiles.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Article
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Slideshow
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.intuition.szfiles.core.feature.FileType
import com.intuition.szfiles.core.vfs.FileEntry

/** What kind of file an entry is, for badges, colours, previews and search filters (DESIGN.md § 4). */
enum class FileKind(val icon: ImageVector, val light: Long, val dark: Long, val label: String) {
    FOLDER(Icons.Rounded.Folder, 0xFF3584E4, 0xFF62A0EA, "Folder"),
    IMAGE(Icons.Rounded.Image, 0xFF2190A4, 0xFF5BC8DB, "Image"),
    VIDEO(Icons.Rounded.Movie, 0xFF9141AC, 0xFFC38ADB, "Video"),
    AUDIO(Icons.Rounded.MusicNote, 0xFFE66100, 0xFFFFA348, "Audio"),
    PDF(Icons.Rounded.PictureAsPdf, 0xFFE01B24, 0xFFFF7B7F, "PDF document"),
    DOCUMENT(Icons.Rounded.Description, 0xFF1C71D8, 0xFF62A0EA, "Document"),
    SPREADSHEET(Icons.Rounded.TableChart, 0xFF26A269, 0xFF57E389, "Spreadsheet"),
    SLIDES(Icons.Rounded.Slideshow, 0xFFC88800, 0xFFF5C211, "Presentation"),
    ARCHIVE(Icons.Rounded.FolderZip, 0xFF865E3C, 0xFFCDAB8F, "Archive"),
    APK(Icons.Rounded.Android, 0xFF3A944A, 0xFF8FF0A4, "Android app"),
    CODE(Icons.Rounded.Code, 0xFF5E5C64, 0xFFC0BFC6, "Code"),
    TEXT(Icons.AutoMirrored.Rounded.Article, 0xFF5E5C64, 0xFFC0BFC6, "Text"),
    CAD(Icons.Rounded.ViewInAr, 0xFF6F8396, 0xFFA7B8C8, "3D model"),
    OTHER(Icons.AutoMirrored.Rounded.InsertDriveFile, 0xFF77767B, 0xFFB0AFB5, "File");

    /** The kind's colour in the current theme (black on e-ink). */
    @Composable
    @androidx.compose.runtime.ReadOnlyComposable
    fun color(): Color = LocalSz.current.let { if (it.eink) Color.Black else Color(if (it.dark) dark else light) }

    val fileType: FileType
        get() = when (this) {
            FOLDER -> FileType.FOLDER
            IMAGE -> FileType.IMAGE
            VIDEO -> FileType.VIDEO
            AUDIO -> FileType.AUDIO
            PDF, DOCUMENT, SPREADSHEET, SLIDES, TEXT, CODE -> FileType.DOCUMENT
            ARCHIVE -> FileType.ARCHIVE
            APK -> FileType.APK
            CAD, OTHER -> FileType.OTHER
        }

    companion object {
        private val doc = setOf("doc", "docx", "odt", "rtf", "pages", "md", "epub", "wps")
        private val sheet = setOf("xls", "xlsx", "ods", "csv", "numbers", "tsv", "et")
        private val slides = setOf("ppt", "pptx", "odp", "key", "dps")
        private val archive = setOf("zip", "7z", "rar", "tar", "gz", "tgz", "xz", "txz", "bz2", "tbz2", "zst", "lz4", "jar")
        private val code = setOf(
            "kt", "kts", "java", "py", "js", "ts", "tsx", "jsx", "c", "h", "cpp", "hpp", "cc", "rs", "go", "rb", "php",
            "sh", "zsh", "bash", "swift", "m", "mm", "cs", "html", "htm", "css", "scss", "xml", "json", "yaml", "yml",
            "toml", "gradle", "sql", "lua", "dart", "ini", "conf", "properties", "diff", "patch",
        )
        private val text = setOf("txt", "log", "srt", "vtt", "nfo", "cfg")
        private val cad = setOf("step", "stp", "stl", "3mf", "obj", "f3d", "iges", "igs", "dxf", "kicad_pcb", "fcstd")
        private val image = setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp", "avif", "svg", "dng", "ico")
        private val video = setOf("mp4", "mkv", "webm", "mov", "avi", "3gp", "m4v", "ts", "flv", "wmv")
        private val audio = setOf("mp3", "m4a", "aac", "flac", "ogg", "opus", "wav", "amr", "wma", "mid", "midi")

        fun of(e: FileEntry): FileKind = if (e.isDir) FOLDER else of(e.name, e.mime)

        fun of(name: String, mime: String? = null): FileKind {
            val n = name.lowercase()
            val dot = n.lastIndexOf('.')
            val ext = if (dot <= 0) "" else n.substring(dot + 1)
            if (n.endsWith(".tar.gz") || n.endsWith(".tar.xz") || n.endsWith(".tar.bz2") || n.endsWith(".tar.zst")) return ARCHIVE
            return when {
                ext == "pdf" -> PDF
                ext == "apk" || ext == "apks" || ext == "xapk" -> APK
                ext in doc -> DOCUMENT
                ext in sheet -> SPREADSHEET
                ext in slides -> SLIDES
                ext in archive -> ARCHIVE
                ext in cad -> CAD
                ext in image || mime?.startsWith("image/") == true -> IMAGE
                ext in video || mime?.startsWith("video/") == true -> VIDEO
                ext in audio || mime?.startsWith("audio/") == true -> AUDIO
                ext in code -> CODE
                ext in text || mime?.startsWith("text/") == true -> TEXT
                else -> OTHER
            }
        }
    }
}

/** The type badge: a rounded square tinted with the kind's colour and its glyph; outlined on e-ink (DESIGN.md § 4). */
@Composable
fun TypeBadge(kind: FileKind, size: Dp = 40.dp, modifier: Modifier = Modifier, shape: Shape = RoundedCornerShape(size / 4)) {
    val sz = LocalSz.current
    val c = kind.color()
    Box(
        if (sz.eink) modifier.size(size).border(1.5.dp, Color.Black, shape)
        else modifier.size(size).background(c.copy(alpha = sz.badgeAlpha), shape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(kind.icon, contentDescription = null, tint = c, modifier = Modifier.size(size * 0.55f))
    }
}
