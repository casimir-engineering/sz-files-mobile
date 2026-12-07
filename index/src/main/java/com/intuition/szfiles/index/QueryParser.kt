package com.intuition.szfiles.index

import com.intuition.szfiles.core.feature.FileType
import com.intuition.szfiles.core.feature.SearchFilters
import com.intuition.szfiles.core.search.FilterSpan
import com.intuition.szfiles.core.search.FilterSpan.Chip
import com.intuition.szfiles.core.search.InterpretedQuery
import com.intuition.szfiles.core.search.QueryInterpreter
import com.intuition.szfiles.core.vfs.Location
import java.util.Calendar

/**
 * Words to filters in English, Chinese and French: "pdf from wechat last week", "微信 上周 pdf", "photos de juin",
 * "big videos", "contrat 2024年3月". Latin words match whole words; Chinese words match anywhere. A connector
 * before a filter word ("from", "de", "in", "来自", "的") goes with it.
 */
internal object QueryParser : QueryInterpreter {

    private class Builder(val now: Long) {
        var types = mutableSetOf<FileType>()
        var exts = mutableSetOf<String>()
        var after: Long? = null
        var before: Long? = null
        var minSize: Long? = null
        var maxSize: Long? = null
        var apps = mutableSetOf<String>()
        var locations = mutableSetOf<Location.Kind>()
        var starred = false
    }

    private class Rule(val chip: Chip, val label: String, val apply: Builder.() -> Unit)

    private val connectors = listOf(
        "from", "in", "on", "via", "of", "de", "du", "des", "d'", "dans", "sur", "en", "par",
        "来自", "从", "的", "在", "於", "于",
    )

    private const val MB = 1024L * 1024

    /** Phrase → rule; built once (dates are computed when applied). */
    private val phrases: List<Pair<String, Rule>> by lazy {
        val out = ArrayList<Pair<String, Rule>>()
        fun add(words: List<String>, rule: Rule) { for (w in words) out += w to rule }
        fun type(t: FileType, label: String, words: List<String>) = add(words, Rule(Chip.TYPE, label) { types += t })
        fun ext(label: String, exts: List<String>, t: FileType, words: List<String>) =
            add(words, Rule(Chip.TYPE, label) { this.exts += exts; types += t })

        type(FileType.IMAGE, "Images", listOf("photo", "photos", "picture", "pictures", "pic", "pics", "image", "images",
            "照片", "图片", "相片", "图像", "圖片", "相片"))
        type(FileType.VIDEO, "Videos", listOf("video", "videos", "vidéo", "vidéos", "film", "films", "movie", "movies",
            "视频", "影片", "录像", "視頻", "影音"))
        type(FileType.AUDIO, "Audio", listOf("audio", "music", "song", "songs", "recording", "recordings", "voice",
            "musique", "chanson", "chansons", "enregistrement", "enregistrements", "音乐", "歌曲", "音频", "录音", "語音", "语音"))
        type(FileType.DOCUMENT, "Documents", listOf("document", "documents", "doc", "docs", "文档", "文檔", "资料"))
        type(FileType.FOLDER, "Folders", listOf("folder", "folders", "directory", "dossier", "dossiers", "répertoire",
            "文件夹", "目录", "資料夾"))
        type(FileType.ARCHIVE, "Archives", listOf("archive", "archives", "compressed", "压缩包", "压缩文件", "壓縮檔"))
        type(FileType.APK, "APKs", listOf("apk", "apks", "installer", "installers", "安装包"))
        ext("PDF", listOf("pdf"), FileType.DOCUMENT, listOf("pdf", "pdfs"))
        ext("Word", listOf("doc", "docx", "odt", "rtf", "wps"), FileType.DOCUMENT, listOf("word", "docx"))
        ext("Spreadsheets", listOf("xls", "xlsx", "csv", "ods", "et", "numbers"), FileType.DOCUMENT,
            listOf("excel", "xlsx", "xls", "spreadsheet", "spreadsheets", "tableur", "表格", "电子表格"))
        ext("Slides", listOf("ppt", "pptx", "key", "odp", "dps"), FileType.DOCUMENT,
            listOf("ppt", "pptx", "powerpoint", "slides", "presentation", "présentation", "diaporama", "幻灯片", "演示文稿", "课件"))
        ext("Text", listOf("txt", "md"), FileType.DOCUMENT, listOf("txt", "markdown"))
        ext("ZIP", listOf("zip"), FileType.ARCHIVE, listOf("zip"))
        ext("RAR", listOf("rar"), FileType.ARCHIVE, listOf("rar"))
        ext("E-books", listOf("epub", "mobi", "azw3"), FileType.DOCUMENT, listOf("epub", "ebook", "ebooks", "电子书"))
        for (e in listOf("mp3", "mp4", "jpg", "jpeg", "png", "gif", "heic", "mov", "mkv", "flac", "wav", "7z", "csv")) {
            val t = Kinds.typeOf(e, false)
            ext(e.uppercase(), listOf(e) + if (e == "jpg") listOf("jpeg") else emptyList(), t, listOf(e))
        }

        for (s in Sources.all) for (w in s.words) out += w to Rule(Chip.APP, s.label) { apps += s.packages }
        add(listOf("browser", "browsers", "navigateur", "浏览器", "瀏覽器"), Rule(Chip.APP, "Browsers") {
            apps += Sources.all.filter { it.browser }.flatMap { it.packages }
        })

        fun date(label: String, words: List<String>, range: (Long) -> Pair<Long?, Long?>) =
            add(words, Rule(Chip.DATE, label) { val (a, b) = range(now); after = a; before = b })
        date("Today", listOf("today", "aujourd'hui", "aujourd’hui", "今天", "今日")) { n -> day(n, 0) to null }
        date("Yesterday", listOf("yesterday", "hier", "昨天", "昨日")) { n -> day(n, -1) to day(n, 0) }
        date("This week", listOf("this week", "cette semaine", "本周", "这周", "这个星期", "本星期", "這週")) { n -> week(n, 0) to null }
        date("Last week", listOf("last week", "la semaine dernière", "semaine dernière", "la semaine derniere",
            "上周", "上个星期", "上星期", "上週")) { n -> week(n, -1) to week(n, 0) }
        date("Last 7 days", listOf("past week", "last 7 days", "past 7 days", "7 derniers jours", "最近一周", "近一周", "最近7天")) { n ->
            n - 7 * NameIndex.DAY_MS to null
        }
        date("This month", listOf("this month", "ce mois", "ce mois-ci", "本月", "这个月")) { n -> month(n, 0) to null }
        date("Last month", listOf("last month", "le mois dernier", "mois dernier", "上个月", "上月")) { n -> month(n, -1) to month(n, 0) }
        date("This year", listOf("this year", "cette année", "cette annee", "今年")) { n -> year(n, 0) to null }
        date("Last year", listOf("last year", "l'année dernière", "l’année dernière", "année dernière", "去年")) { n -> year(n, -1) to year(n, 0) }
        date("Recent", listOf("recent", "recently", "récent", "récents", "récemment", "最近", "最新")) { n -> n - 30 * NameIndex.DAY_MS to null }

        val months = listOf(
            listOf("january", "janvier", "一月"), listOf("february", "février", "fevrier", "二月"),
            listOf("march", "mars", "三月"), listOf("april", "avril", "四月"), listOf("may", "mai", "五月"),
            listOf("june", "juin", "六月"), listOf("july", "juillet", "七月"), listOf("august", "août", "aout", "八月"),
            listOf("september", "septembre", "九月"), listOf("october", "octobre", "十月"),
            listOf("november", "novembre", "十一月"), listOf("december", "décembre", "decembre", "十二月"),
        )
        for ((m, words) in months.withIndex()) {
            val label = words[0].replaceFirstChar { it.uppercase() }
            date(label, words + "${m + 1}月") { n -> monthRange(n, m, null) }
        }

        fun size(label: String, words: List<String>, min: Long?, max: Long?) =
            add(words, Rule(Chip.SIZE, label) { minSize = min; maxSize = max })
        size("Over 100 MB", listOf("big", "large", "huge", "big files", "large files", "gros", "gros fichiers",
            "volumineux", "大文件", "大的"), 100 * MB, null)
        size("Under 1 MB", listOf("small", "small files", "petit", "petits", "petits fichiers", "小文件"), null, MB)

        add(listOf("starred", "favorite", "favorites", "favourite", "favourites", "favori", "favoris", "收藏", "星标"),
            Rule(Chip.STARRED, "Starred") { starred = true })
        add(listOf("sd card", "sdcard", "carte sd", "sd卡", "存储卡"), Rule(Chip.LOCATION, "SD card") { locations += Location.Kind.SD_CARD })
        add(listOf("usb", "u盘", "clé usb", "cle usb"), Rule(Chip.LOCATION, "USB") { locations += Location.Kind.USB })
        out.sortedByDescending { it.first.length }
    }

    private val sizeRe = Regex(
        "(>|≥|over|above|bigger than|larger than|more than|plus de|plus grand que|超过|大于|<|≤|under|below|smaller than|less than|moins de|小于|不到)\\s*" +
            "(\\d+(?:[.,]\\d+)?)\\s*(kb|k|mb|m|gb|g|ko|mo|go)\\b", RegexOption.IGNORE_CASE,
    )
    private val ymRe = Regex("(\\d{4})\\s*年\\s*(\\d{1,2})\\s*月|(\\d{4})-(\\d{1,2})(?![\\d-])")
    private val yearRe = Regex("(?:\\b(?:in|en|from|de|since|depuis)\\s+(\\d{4})\\b|(\\d{4})\\s*年)")

    override fun interpret(text: String): InterpretedQuery = interpret(text, System.currentTimeMillis())

    fun interpret(text: String, now: Long): InterpretedQuery {
        // A path being typed ("/sdcard/Documents", "~/Download", "sftp://host/dir") is not a sentence of filters.
        val t = text.trimStart()
        if (t.startsWith("/") || t.startsWith("~") || "://" in t) return InterpretedQuery(text, text, SearchFilters())
        val lower = text.lowercase()
        val taken = BooleanArray(text.length)
        val spans = ArrayList<FilterSpan>()
        val b = Builder(now)

        fun claim(start: Int, end: Int, chip: Chip, label: String) {
            var s = start
            // Absorb a connector right before ("from wechat", "photos de juin", "来自微信").
            var k = s
            while (k > 0 && lower[k - 1] == ' ') k--
            for (c in connectors) {
                val cs = k - c.length
                if (cs >= 0 && lower.startsWith(c, cs) && (cs == 0 || !isWordChar(lower[cs - 1]) || isCjk(c[0])) &&
                    (taken.slice(cs until k).none { it })
                ) { s = cs; break }
            }
            for (i in s until end) taken[i] = true
            spans += FilterSpan(s, end, chip, label)
        }

        // Sizes with numbers ("over 10 MB", "<5mb").
        for (m in sizeRe.findAll(lower)) {
            val n = m.groupValues[2].replace(',', '.').toDoubleOrNull() ?: continue
            val unit = when (m.groupValues[3].lowercase().first()) { 'k' -> 1024L; 'm' -> MB; else -> 1024 * MB }
            val bytes = (n * unit).toLong()
            val op = m.groupValues[1].lowercase()
            val less = op.startsWith("<") || op.startsWith("≤") || op in setOf("under", "below", "smaller than", "less than", "moins de", "小于", "不到")
            if (less) b.maxSize = bytes else b.minSize = bytes
            claim(m.range.first, m.range.last + 1, Chip.SIZE, (if (less) "Under " else "Over ") + m.groupValues[2] + " " + m.groupValues[3].uppercase())
        }
        // Year + month ("2024年3月", "2024-03").
        for (m in ymRe.findAll(lower)) {
            if (taken[m.range.first]) continue
            val y = (m.groupValues[1].ifEmpty { m.groupValues[3] }).toInt()
            val mo = (m.groupValues[2].ifEmpty { m.groupValues[4] }).toInt() - 1
            if (mo !in 0..11 || y !in 1970..2100) continue
            val (a, e) = monthRange(now, mo, y)
            b.after = a; b.before = e
            claim(m.range.first, m.range.last + 1, Chip.DATE, "${m.groupValues[0].trim()}")
        }

        // Phrases, longest first, scanning left to right.
        var i = 0
        while (i < lower.length) {
            if (taken[i] || (i > 0 && isWordChar(lower[i - 1]) && !isCjk(lower[i]) && !isCjk(lower[i - 1]))) { i++; continue }
            var matched = false
            for ((p, rule) in phrases) {
                if (!lower.startsWith(p, i)) continue
                val end = i + p.length
                val cjk = isCjk(p.last())
                if (!cjk && end < lower.length && isWordChar(lower[end]) && !isCjk(lower[end])) continue
                if ((i until end).any { taken[it] }) continue
                // A month name followed by a year ("juin 2024", "june 2024").
                var e = end
                if (rule.chip == Chip.DATE) Regex("^\\s+(\\d{4})\\b").find(lower.substring(end))?.let { ym ->
                    val y = ym.groupValues[1].toInt()
                    val mi = monthIndex(p)
                    if (mi != null && y in 1970..2100) { e = end + ym.range.last + 1; val (a, z) = monthRange(now, mi, y); rule.apply(b); b.after = a; b.before = z }
                    else rule.apply(b)
                } ?: rule.apply(b) else rule.apply(b)
                claim(i, e, rule.chip, rule.label)
                i = e
                matched = true
                break
            }
            if (!matched) i++
        }
        // A year with a connector ("in 2024", "2024年").
        for (m in yearRe.findAll(lower)) {
            if ((m.range).any { taken[it] }) continue
            val y = (m.groupValues[1].ifEmpty { m.groupValues[2] }).toInt()
            if (y !in 1970..2100) continue
            b.after = cal(now) { clear(); set(y, 0, 1) }; b.before = cal(now) { clear(); set(y + 1, 0, 1) }
            claim(m.range.first, m.range.last + 1, Chip.DATE, y.toString())
        }

        val rest = buildString {
            for (k in text.indices) append(if (taken[k]) ' ' else text[k])
        }.trim().replace(Regex("\\s+"), " ")
        val filters = SearchFilters(
            types = b.types, modifiedAfter = b.after, modifiedBefore = b.before, minSize = b.minSize, maxSize = b.maxSize,
            locationKinds = b.locations, sourceApps = b.apps, starredOnly = b.starred,
        )
        return InterpretedQuery(text, rest, filters, b.exts, spans.sortedBy { it.start })
    }

    private fun monthIndex(p: String): Int? {
        val all = listOf(
            "january janvier 一月", "february février fevrier 二月", "march mars 三月", "april avril 四月", "may mai 五月",
            "june juin 六月", "july juillet 七月", "august août aout 八月", "september septembre 九月",
            "october octobre 十月", "november novembre 十一月", "december décembre decembre 十二月",
        )
        return all.indexOfFirst { p in it.split(' ') }.takeIf { it >= 0 }
    }

    private fun isWordChar(c: Char) = c.isLetterOrDigit() || c == '\''
    private fun isCjk(c: Char) = c.code in 0x2E80..0x9FFF || c.code in 0xF900..0xFAFF || c.code in 0x3000..0x303F

    // ---- dates (local time) -------------------------------------------------------------------------------------

    private inline fun cal(now: Long, block: Calendar.() -> Unit): Long =
        Calendar.getInstance().apply { timeInMillis = now; block() }.timeInMillis

    private fun midnight(c: Calendar) { c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0) }

    private fun day(now: Long, delta: Int) = cal(now) { midnight(this); add(Calendar.DAY_OF_MONTH, delta) }

    private fun week(now: Long, delta: Int) = cal(now) {
        midnight(this)
        firstDayOfWeek = Calendar.MONDAY
        val dow = (get(Calendar.DAY_OF_WEEK) + 5) % 7 // Monday = 0
        add(Calendar.DAY_OF_MONTH, -dow + 7 * delta)
    }

    private fun month(now: Long, delta: Int) = cal(now) { midnight(this); set(Calendar.DAY_OF_MONTH, 1); add(Calendar.MONTH, delta) }

    private fun year(now: Long, delta: Int) = cal(now) { midnight(this); set(Calendar.DAY_OF_YEAR, 1); add(Calendar.YEAR, delta) }

    /** Month [m] (0-based) of [y], or its latest occurrence not in the future when [y] is null. */
    private fun monthRange(now: Long, m: Int, y: Int?): Pair<Long, Long> {
        val c = Calendar.getInstance().apply { timeInMillis = now }
        val year = y ?: if (m <= c.get(Calendar.MONTH)) c.get(Calendar.YEAR) else c.get(Calendar.YEAR) - 1
        val a = Calendar.getInstance().apply { clear(); set(year, m, 1) }.timeInMillis
        val b = Calendar.getInstance().apply { clear(); set(year, m, 1); add(Calendar.MONTH, 1) }.timeInMillis
        return a to b
    }
}
