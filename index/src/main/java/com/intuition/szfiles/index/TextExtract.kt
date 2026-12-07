package com.intuition.szfiles.index

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.zip.Inflater
import java.util.zip.ZipFile

/**
 * Text of a file for search, up to [MAX_CHARS]: plain text and code (UTF-8, UTF-16 or GB18030), Office Open XML and
 * OpenDocument (the XML inside the zip), and PDF with a small extractor (Flate streams, object streams, ToUnicode
 * maps, so Chinese PDFs made by Word or WPS read correctly). Returns null when there is nothing to read.
 */
internal object TextExtract {
    const val MAX_CHARS = 6000
    private const val MAX_PLAIN_BYTES = 256 * 1024
    private const val MAX_PDF_BYTES = 30L * 1024 * 1024
    private const val MAX_XML_BYTES = 4 * 1024 * 1024

    fun extract(file: File, ext: String): String? = try {
        val raw = when {
            ext == "pdf" -> if (file.length() <= MAX_PDF_BYTES) Pdf(file.readBytes()).text() else null
            ext in Kinds.office -> office(file, ext)
            ext in Kinds.plainText -> plain(file).let { if (ext == "html" || ext == "htm" || ext == "xml") stripXml(it) else it }
            else -> null
        }
        raw?.let(::tidy)?.takeIf { it.isNotBlank() }
    } catch (_: Throwable) {
        null
    }

    /** One space between words, none between Chinese/Japanese characters (PDFs often place each one apart). */
    private fun tidy(s: String): String {
        val sb = StringBuilder(minOf(s.length, MAX_CHARS))
        var space = false
        for (c in s) {
            if (sb.length >= MAX_CHARS) break
            if (c.isWhitespace() || c.code < 32) { space = true; continue }
            if (space && sb.isNotEmpty() && !(cjk(sb[sb.length - 1]) && cjk(c))) sb.append(' ')
            space = false
            sb.append(c)
        }
        return sb.toString()
    }

    private fun cjk(c: Char) = c.code in 0x2E80..0x9FFF || c.code in 0xF900..0xFAFF || c.code in 0xFF00..0xFFEF

    // ---- plain text ------------------------------------------------------------------------------------------

    private fun plain(file: File): String {
        val bytes = file.inputStream().use { it.readNBytesCompat(MAX_PLAIN_BYTES) }
        return decode(bytes)
    }

    fun decode(bytes: ByteArray): String {
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return String(bytes, Charsets.UTF_16LE)
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return String(bytes, Charsets.UTF_16BE)
        // A size cap may cut the last UTF-8 sequence: retry without up to 3 trailing bytes before trying GB18030.
        for (cut in 0..3) {
            if (bytes.size - cut <= 0) break
            try {
                return Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, 0, bytes.size - cut)).toString()
            } catch (_: CharacterCodingException) {
            }
        }
        return String(bytes, Charset.forName("GB18030"))
    }

    // ---- Office ----------------------------------------------------------------------------------------------

    private fun office(file: File, ext: String): String? = ZipFile(file).use { zip ->
        val names = zip.entries().asSequence().map { it.name }.toList()
        val parts = when (ext) {
            "docx" -> listOf("word/document.xml") + names.filter { it.startsWith("word/header") || it.startsWith("word/footnotes") }
            "xlsx" -> listOf("xl/sharedStrings.xml") + names.filter { it.startsWith("xl/worksheets/sheet") }.sorted().take(3)
            "pptx" -> names.filter { it.startsWith("ppt/slides/slide") && it.endsWith(".xml") }
                .sortedBy { it.removePrefix("ppt/slides/slide").removeSuffix(".xml").toIntOrNull() ?: 0 }
            else -> listOf("content.xml")
        }
        val sb = StringBuilder()
        for (p in parts) {
            val e = zip.getEntry(p) ?: continue
            val xml = zip.getInputStream(e).use { String(it.readNBytesCompat(MAX_XML_BYTES), Charsets.UTF_8) }
            sb.append(stripXml(xml)).append(' ')
            if (sb.length > MAX_CHARS * 2) break
        }
        sb.toString()
    }

    private val blockEnd = Regex("</(w:p|a:p|text:p|text:h|row|si)>|<(w:br|w:tab|text:tab|text:line-break)[^>]*/>")
    private val tag = Regex("<[^>]*>")
    private val entity = Regex("&(#x?[0-9a-fA-F]+|amp|lt|gt|quot|apos|nbsp);")

    fun stripXml(xml: String): String {
        val t = tag.replace(blockEnd.replace(xml, " "), "")
        return entity.replace(t) { m ->
            when (val v = m.groupValues[1]) {
                "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"; "nbsp" -> " "
                else -> runCatching {
                    val cp = if (v.startsWith("#x") || v.startsWith("#X")) v.substring(2).toInt(16) else v.substring(1).toInt()
                    String(Character.toChars(cp))
                }.getOrDefault(" ")
            }
        }
    }

    private fun java.io.InputStream.readNBytesCompat(n: Int): ByteArray {
        val out = ByteArrayOutputStream(minOf(n, 64 * 1024))
        val buf = ByteArray(16 * 1024)
        var left = n
        while (left > 0) {
            val r = read(buf, 0, minOf(buf.size, left))
            if (r < 0) break
            out.write(buf, 0, r); left -= r
        }
        return out.toByteArray()
    }
}

/**
 * A small PDF text extractor: enough for search. Reads every indirect object (also inside object streams), maps
 * font resource names to their ToUnicode CMaps, and runs the text operators of every content stream.
 */
private class Pdf(private val b: ByteArray) {
    private class Obj(val dict: String, val stream: ByteArray?)

    private val objs = HashMap<Int, Obj>()

    fun text(): String {
        parseObjects()
        val fonts = fontMaps()
        val pages = objs.entries.filter { isType(it.value.dict, "Page") }.sortedBy { it.key }
        val contentIds = LinkedHashSet<Int>()
        for ((_, p) in pages) for (r in refsOf(p.dict, "Contents")) contentIds += r
        // Pages first, in order; then form XObjects that carry text.
        for ((id, o) in objs) if (o.stream != null && "/Form" in o.dict && id !in contentIds) contentIds += id
        val sb = StringBuilder()
        for (id in contentIds) {
            val s = objs[id]?.stream ?: continue
            runContent(s, fonts, sb)
            sb.append('\n')
            if (sb.length > TextExtract.MAX_CHARS * 2) break
        }
        return sb.toString()
    }

    // ---- objects ---------------------------------------------------------------------------------------------

    private fun parseObjects() {
        val s = String(b, Charsets.ISO_8859_1)
        val objRe = Regex("(\\d+)\\s+(\\d+)\\s+obj\\b")
        var from = 0
        while (true) {
            val m = objRe.find(s, from) ?: break
            val num = m.groupValues[1].toInt()
            var i = m.range.last + 1
            while (i < s.length && s[i].isWhitespace()) i++
            if (s.startsWith("<<", i)) {
                val dictEnd = dictEnd(s, i)
                val dict = s.substring(i, dictEnd)
                var j = dictEnd
                while (j < s.length && s[j].isWhitespace()) j++
                if (s.startsWith("stream", j)) {
                    var ds = j + 6
                    if (ds < s.length && s[ds] == '\r') ds++
                    if (ds < s.length && s[ds] == '\n') ds++
                    var de = s.indexOf("endstream", ds).let { if (it < 0) s.length else it }
                    from = de
                    while (de > ds && (s[de - 1] == '\n' || s[de - 1] == '\r')) de--
                    val decoded = decodeStream(dict, b.copyOfRange(ds, de))
                    objs[num] = Obj(dict, decoded)
                    if (decoded != null && isType(dict, "ObjStm")) objectStream(dict, decoded)
                    continue
                }
                objs[num] = Obj(dict, null)
                from = dictEnd
            } else {
                val end = s.indexOf("endobj", i).let { if (it < 0) s.length else it }
                objs.putIfAbsent(num, Obj(s.substring(i, end), null))
                from = end
            }
        }
    }

    /** Index just after the `>>` closing the dictionary that starts at [start]. */
    private fun dictEnd(s: String, start: Int): Int {
        var depth = 0
        var i = start
        while (i < s.length - 1) {
            val c = s[i]
            if (c == '<' && s[i + 1] == '<') { depth++; i += 2; continue }
            if (c == '>' && s[i + 1] == '>') { depth--; i += 2; if (depth == 0) return i; continue }
            if (c == '(') { // literal string: skip, honouring escapes and nesting
                var d = 0
                while (i < s.length) {
                    val ch = s[i]
                    if (ch == '\\') { i += 2; continue }
                    if (ch == '(') d++ else if (ch == ')') { d--; if (d == 0) break }
                    i++
                }
            }
            i++
        }
        return s.length
    }

    private fun objectStream(dict: String, data: ByteArray) {
        val n = Regex("/N\\s+(\\d+)").find(dict)?.groupValues?.get(1)?.toInt() ?: return
        val first = Regex("/First\\s+(\\d+)").find(dict)?.groupValues?.get(1)?.toInt() ?: return
        val s = String(data, Charsets.ISO_8859_1)
        val head = s.substring(0, minOf(first, s.length)).trim().split(Regex("\\s+")).mapNotNull { it.toIntOrNull() }
        for (i in 0 until minOf(n, head.size / 2)) {
            val num = head[2 * i]
            val off = first + head[2 * i + 1]
            val next = if (i + 1 < head.size / 2) first + head[2 * i + 3] else s.length
            if (off in 0..s.length && next in off..s.length) objs.putIfAbsent(num, Obj(s.substring(off, next), null))
        }
    }

    private fun decodeStream(dict: String, data: ByteArray): ByteArray? {
        val filter = Regex("/Filter\\s*(\\[[^\\]]*\\]|/\\w+)").find(dict)?.groupValues?.get(1) ?: return data
        val names = Regex("/(\\w+)").findAll(filter).map { it.groupValues[1] }.toList()
        var d: ByteArray = data
        for (f in names) {
            d = when (f) {
                "FlateDecode", "Fl" -> inflate(d) ?: return null
                "ASCII85Decode", "A85" -> ascii85(d)
                "ASCIIHexDecode", "AHx" -> asciiHex(d)
                else -> return null // images and rare filters: no text
            }
        }
        return d
    }

    private fun ascii85(d: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(d.size)
        var acc = 0L
        var n = 0
        var i = if (d.size >= 2 && d[0] == '<'.code.toByte() && d[1] == '~'.code.toByte()) 2 else 0
        while (i < d.size) {
            val c = d[i++].toInt() and 0xFF
            if (c == '~'.code) break
            if (c <= 32) continue
            if (c == 'z'.code && n == 0) { repeat(4) { out.write(0) }; continue }
            acc = acc * 85 + (c - 33)
            if (++n == 5) {
                for (k in 3 downTo 0) out.write(((acc shr (8 * k)) and 0xFF).toInt())
                acc = 0; n = 0
            }
        }
        if (n > 0) {
            for (k in n until 5) acc = acc * 85 + 84
            for (k in 3 downTo 4 - (n - 1)) out.write(((acc shr (8 * k)) and 0xFF).toInt())
        }
        return out.toByteArray()
    }

    private fun asciiHex(d: ByteArray): ByteArray {
        val hex = String(d, Charsets.ISO_8859_1).substringBefore('>').filter { it.isLetterOrDigit() }
        val h = if (hex.length % 2 == 1) hex + "0" else hex
        return ByteArray(h.length / 2) { h.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    }

    private fun inflate(data: ByteArray): ByteArray? {
        val inf = Inflater()
        inf.setInput(data)
        val out = ByteArrayOutputStream(data.size * 3)
        val buf = ByteArray(32 * 1024)
        return try {
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n == 0) { if (inf.needsInput() || inf.needsDictionary()) break }
                out.write(buf, 0, n)
                if (out.size() > 16 * 1024 * 1024) break
            }
            out.toByteArray()
        } catch (_: Exception) {
            if (out.size() > 0) out.toByteArray() else null
        } finally {
            inf.end()
        }
    }

    private fun isType(dict: String, type: String) = Regex("/Type\\s*/$type\\b").containsMatchIn(dict)

    private fun refsOf(dict: String, key: String): List<Int> {
        val m = Regex("/$key\\s*(\\[[^\\]]*\\]|\\d+\\s+\\d+\\s+R)").find(dict) ?: return emptyList()
        return Regex("(\\d+)\\s+\\d+\\s+R").findAll(m.groupValues[1]).map { it.groupValues[1].toInt() }.toList()
    }

    // ---- fonts -----------------------------------------------------------------------------------------------

    private class Font(val cmap: Map<Int, String>?, val twoByte: Boolean)

    /** Font resource name ("F1") → its decoding, from every /Font resource dictionary in the file. */
    private fun fontMaps(): Map<String, Font> {
        val out = HashMap<String, Font>()
        val fontDictRe = Regex("/Font\\s*(<<(?:[^<>]|<[^<>]*>)*>>|\\d+\\s+\\d+\\s+R)")
        val entryRe = Regex("/([^\\s/<>\\[\\]()]+)\\s+(\\d+)\\s+\\d+\\s+R")
        val cache = HashMap<Int, Font>()
        for (o in objs.values) {
            for (m in fontDictRe.findAll(o.dict)) {
                var d = m.groupValues[1]
                if (d.endsWith("R")) d = objs[d.trim().split(Regex("\\s+"))[0].toInt()]?.dict ?: continue
                for (e in entryRe.findAll(d)) {
                    val name = e.groupValues[1]
                    val fid = e.groupValues[2].toInt()
                    if (name in out) continue
                    out[name] = cache.getOrPut(fid) { font(fid) }
                }
            }
        }
        return out
    }

    private fun font(id: Int): Font {
        val dict = objs[id]?.dict ?: return Font(null, false)
        val twoByte = "/Type0" in dict || "Identity-H" in dict || "Identity-V" in dict
        val tu = refsOf(dict, "ToUnicode").firstOrNull()?.let { objs[it]?.stream } ?: return Font(null, twoByte)
        return Font(cmap(String(tu, Charsets.ISO_8859_1)), twoByte)
    }

    private fun cmap(s: String): Map<Int, String> {
        val map = HashMap<Int, String>()
        val hex = Regex("<([0-9A-Fa-f]+)>")
        for (block in Regex("beginbfchar(.*?)endbfchar", RegexOption.DOT_MATCHES_ALL).findAll(s)) {
            val hs = hex.findAll(block.groupValues[1]).map { it.groupValues[1] }.toList()
            for (i in 0 until hs.size / 2) map[hs[2 * i].toInt(16)] = utf16(hs[2 * i + 1])
        }
        for (block in Regex("beginbfrange(.*?)endbfrange", RegexOption.DOT_MATCHES_ALL).findAll(s)) {
            val lineRe = Regex("<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>\\s*(<[0-9A-Fa-f]+>|\\[[^\\]]*\\])")
            for (l in lineRe.findAll(block.groupValues[1])) {
                val lo = l.groupValues[1].toInt(16)
                val hi = l.groupValues[2].toInt(16)
                if (hi - lo > 65535 || hi < lo) continue
                val dst = l.groupValues[3]
                if (dst.startsWith("[")) {
                    hex.findAll(dst).forEachIndexed { k, h -> map[lo + k] = utf16(h.groupValues[1]) }
                } else {
                    val base = dst.trim('<', '>')
                    val prefix = if (base.length > 4) utf16(base.dropLast(4)) else ""
                    val last = base.takeLast(4).toInt(16)
                    for (c in lo..hi) map[c] = prefix + String(Character.toChars((last + c - lo).coerceIn(0, 0x10FFFF)))
                }
            }
        }
        return map
    }

    private fun utf16(h: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i + 4 <= h.length) { sb.append(h.substring(i, i + 4).toInt(16).toChar()); i += 4 }
        if (i < h.length && h.length <= 2) sb.append(h.toInt(16).toChar())
        return sb.toString()
    }

    // ---- content streams -------------------------------------------------------------------------------------

    private fun runContent(data: ByteArray, fonts: Map<String, Font>, out: StringBuilder) {
        var font: Font? = null
        val operands = ArrayList<Any>()
        var i = 0
        val n = data.size
        var lastY = Float.NaN
        fun show(bytes: ByteArray) { out.append(decodeText(bytes, font)) }
        while (i < n) {
            val c = data[i].toInt() and 0xFF
            when {
                c == '('.code -> { val (s, j) = literal(data, i); operands.add(s); i = j }
                c == '<'.code && i + 1 < n && data[i + 1] == '<'.code.toByte() -> {
                    // Inline dictionary (e.g. marked content properties): skip it.
                    var depth = 0; var j = i
                    while (j < n - 1) {
                        if (data[j] == '<'.code.toByte() && data[j + 1] == '<'.code.toByte()) { depth++; j += 2; continue }
                        if (data[j] == '>'.code.toByte() && data[j + 1] == '>'.code.toByte()) { depth--; j += 2; if (depth == 0) break; continue }
                        j++
                    }
                    i = j
                }
                c == '<'.code -> {
                    val end = indexOf(data, '>'.code.toByte(), i + 1)
                    val hex = String(data, i + 1, end - i - 1, Charsets.ISO_8859_1).filter { it.isLetterOrDigit() }
                    val padded = if (hex.length % 2 == 1) hex + "0" else hex
                    operands.add(ByteArray(padded.length / 2) { k -> padded.substring(2 * k, 2 * k + 2).toInt(16).toByte() })
                    i = end + 1
                }
                c == '['.code -> { operands += Marker; i++ }
                c == ']'.code -> {
                    val k = operands.lastIndexOf(Marker)
                    if (k >= 0) {
                        val arr = ArrayList(operands.subList(k + 1, operands.size))
                        while (operands.size > k) operands.removeAt(operands.size - 1)
                        operands.add(arr)
                    }
                    i++
                }
                c == '/'.code -> {
                    var j = i + 1
                    while (j < n && !isDelim(data[j])) j++
                    operands += Name(String(data, i + 1, j - i - 1, Charsets.ISO_8859_1)); i = j
                }
                c == '%'.code -> { while (i < n && data[i] != '\n'.code.toByte() && data[i] != '\r'.code.toByte()) i++ }
                isSpace(c) -> i++
                c == '-'.code || c == '+'.code || c == '.'.code || c in '0'.code..'9'.code -> {
                    var j = i + 1
                    while (j < n && (data[j] == '.'.code.toByte() || data[j] in '0'.code.toByte()..'9'.code.toByte())) j++
                    operands += String(data, i, j - i, Charsets.ISO_8859_1).toFloatOrNull() ?: 0f; i = j
                }
                else -> {
                    var j = i
                    while (j < n && !isDelim(data[j]) && !isSpace(data[j].toInt() and 0xFF)) j++
                    if (j == i) j++
                    val op = String(data, i, j - i, Charsets.ISO_8859_1)
                    i = j
                    when (op) {
                        "BI" -> { // inline image: skip to EI
                            val ei = indexOfSeq(data, "EI".toByteArray(), i)
                            i = if (ei < 0) n else ei + 2
                        }
                        "Tf" -> font = (operands.getOrNull(operands.size - 2) as? Name)?.let { fonts[it.v] }
                        "Tj", "'", "\"" -> { if (op != "Tj") out.append('\n'); (operands.lastOrNull() as? ByteArray)?.let(::show) }
                        "TJ" -> (operands.lastOrNull() as? List<*>)?.forEach { e ->
                            when (e) {
                                is ByteArray -> show(e)
                                is Float -> if (e < -180f) out.append(' ')
                            }
                        }
                        "Td", "TD" -> {
                            val y = operands.getOrNull(operands.size - 1) as? Float ?: 0f
                            if (y != 0f) out.append('\n') else out.append(' ')
                        }
                        "Tm" -> {
                            val y = operands.getOrNull(operands.size - 1) as? Float ?: 0f
                            if (!lastY.isNaN() && y != lastY) out.append('\n') else out.append(' ')
                            lastY = y
                        }
                        "T*" -> out.append('\n')
                        "ET" -> out.append(' ')
                    }
                    operands.clear()
                }
            }
        }
    }

    private fun decodeText(bytes: ByteArray, font: Font?): String {
        val cmap = font?.cmap
        if (cmap != null) {
            val sb = StringBuilder()
            val two = font.twoByte || (cmap.keys.any { it > 0xFF })
            var k = 0
            while (k < bytes.size) {
                val code = if (two && k + 1 < bytes.size) ((bytes[k].toInt() and 0xFF) shl 8) or (bytes[k + 1].toInt() and 0xFF)
                else bytes[k].toInt() and 0xFF
                k += if (two && k + 1 < bytes.size) 2 else 1
                sb.append(cmap[code] ?: "")
            }
            return sb.toString()
        }
        if (font?.twoByte == true) return "" // CID font without a map: unreadable
        return String(bytes, Charset.forName("windows-1252"))
    }

    private object Marker
    private class Name(val v: String)

    private fun literal(d: ByteArray, start: Int): Pair<ByteArray, Int> {
        val out = ByteArrayOutputStream()
        var depth = 0
        var i = start
        while (i < d.size) {
            val c = d[i].toInt() and 0xFF
            when {
                c == '\\'.code && i + 1 < d.size -> {
                    val e = d[i + 1].toInt() and 0xFF
                    i += 2
                    when (e) {
                        'n'.code -> out.write('\n'.code); 'r'.code -> out.write('\r'.code); 't'.code -> out.write('\t'.code)
                        'b'.code -> out.write(8); 'f'.code -> out.write(12)
                        '\r'.code, '\n'.code -> {}
                        in '0'.code..'7'.code -> {
                            var v = e - '0'.code; var k = 0
                            while (k < 2 && i < d.size && (d[i].toInt() and 0xFF) in '0'.code..'7'.code) { v = v * 8 + (d[i] - '0'.code.toByte()); i++; k++ }
                            out.write(v and 0xFF)
                        }
                        else -> out.write(e)
                    }
                    continue
                }
                c == '('.code -> { depth++; if (depth > 1) out.write(c) }
                c == ')'.code -> { depth--; if (depth == 0) return out.toByteArray() to i + 1; out.write(c) }
                else -> out.write(c)
            }
            i++
        }
        return out.toByteArray() to i
    }

    private fun isSpace(c: Int) = c == 32 || c == 10 || c == 13 || c == 9 || c == 12 || c == 0
    private fun isDelim(b: Byte) = b.toInt().toChar() in "()<>[]{}/%" || isSpace(b.toInt() and 0xFF)
    private fun indexOf(d: ByteArray, b: Byte, from: Int): Int { var i = from; while (i < d.size && d[i] != b) i++; return i }
    private fun indexOfSeq(d: ByteArray, s: ByteArray, from: Int): Int {
        var i = from
        while (i <= d.size - s.size) {
            var ok = true
            for (k in s.indices) if (d[i + k] != s[k]) { ok = false; break }
            if (ok && (i + s.size == d.size || isSpace(d[i + s.size].toInt() and 0xFF))) return i
            i++
        }
        return -1
    }
}
