package com.intuition.szfiles.index

import com.intuition.szfiles.core.feature.FileType
import java.text.Normalizer
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Every indexed name in memory, column by column, for instant search: one scan of 200k names takes a few
 * milliseconds and ranks *all* matches (prefix, word start, recency, use), which an SQL index cannot do within a
 * keystroke. Works for any query length and any script (a 1-character Chinese query too).
 *
 * One writer (the indexer thread) and lock-free readers: a reader takes [store] once and only reads slots below
 * the count it saw; arrays are replaced, never shrunk in place, so a reader never sees a torn array.
 */
internal class NameIndex {

    class Store(cap: Int, charCap: Int) {
        var count = 0
        val ids = IntArray(cap)
        val nameStart = IntArray(cap)
        val nameLen = ShortArray(cap)
        val folder = IntArray(cap)
        val mtime = LongArray(cap)
        val size = LongArray(cap)
        val taken = LongArray(cap)
        val type = ByteArray(cap)
        val flags = ByteArray(cap)
        val source = ByteArray(cap)
        val vol = ByteArray(cap)
        val boost = FloatArray(cap)
        var chars = CharArray(charCap)
        var charCount = 0
        val capacity get() = ids.size

        fun copyTo(o: Store, n: Int) {
            System.arraycopy(ids, 0, o.ids, 0, n); System.arraycopy(nameStart, 0, o.nameStart, 0, n)
            System.arraycopy(nameLen, 0, o.nameLen, 0, n); System.arraycopy(folder, 0, o.folder, 0, n)
            System.arraycopy(mtime, 0, o.mtime, 0, n); System.arraycopy(size, 0, o.size, 0, n)
            System.arraycopy(taken, 0, o.taken, 0, n); System.arraycopy(type, 0, o.type, 0, n)
            System.arraycopy(flags, 0, o.flags, 0, n); System.arraycopy(source, 0, o.source, 0, n)
            System.arraycopy(vol, 0, o.vol, 0, n); System.arraycopy(boost, 0, o.boost, 0, n)
        }
    }

    @Volatile
    var store = Store(1024, 32 * 1024)
        private set

    /** Folder paths (original case), their folded form, and their index. Only grows. */
    @Volatile
    var folders: Array<String?> = arrayOfNulls(1024)
        private set
    @Volatile
    private var foldersFolded: Array<String?> = arrayOfNulls(1024)
    @Volatile
    var folderCount = 0
        private set
    private val folderIds = HashMap<String, Int>()

    /** Slot of each database id (-1 = none). */
    private var slotOfId = IntArray(1024) { -1 }
    private var deleted = 0
    private var wastedChars = 0

    val size: Int get() = store.count - deleted

    /** Volume kind per root, set by the indexer ([com.intuition.szfiles.core.vfs.Location.Kind] ordinals). */
    @Volatile
    var volumes: List<Pair<String, Int>> = emptyList()

    // ---- writing (indexer thread only) --------------------------------------------------------------------------

    @Synchronized
    fun put(r: Row) {
        val id = r.id.toInt()
        var s = store
        val folded = fold(r.name)
        val existing = if (id < slotOfId.size) slotOfId[id] else -1
        val slot = if (existing >= 0) existing else {
            if (s.count == s.capacity) s = grow(s, s.capacity * 2)
            s.count
        }
        if (s.charCount + folded.length > s.chars.size) {
            val n = CharArray(max(s.chars.size * 2, s.charCount + folded.length + 1024))
            System.arraycopy(s.chars, 0, n, 0, s.charCount)
            s.chars = n
        }
        if (existing >= 0) wastedChars += s.nameLen[slot]
        folded.toCharArray(s.chars, s.charCount)
        s.nameStart[slot] = s.charCount
        s.nameLen[slot] = min(folded.length, Short.MAX_VALUE.toInt()).toShort()
        s.charCount += folded.length
        s.ids[slot] = id
        s.folder[slot] = folderId(r.parent)
        s.mtime[slot] = r.mtime
        s.size[slot] = r.size
        s.taken[slot] = r.taken
        s.type[slot] = r.type.toByte()
        s.flags[slot] = ((if (r.isDir) DIR else 0) or (if (r.download) DOWNLOAD else 0) or
            (if (r.hidden) HIDDEN else 0)).toByte()
        s.source[slot] = sourceCode(r.source)
        s.vol[slot] = volumeOf(r.path)
        if (existing < 0) {
            if (id >= slotOfId.size) slotOfId = slotOfId.copyOf(max(id + 1, slotOfId.size * 2)).also { a ->
                for (i in slotOfId.size until a.size) a[i] = -1
            }
            slotOfId[id] = slot
            s.boost[slot] = 0f
            s.count++
        }
        if (s !== store) store = s
        if (wastedChars > 256 * 1024 && wastedChars > s.charCount / 3) compact()
    }

    @Synchronized
    fun remove(id: Long) {
        val i = id.toInt()
        if (i >= slotOfId.size || slotOfId[i] < 0) return
        val s = store
        val slot = slotOfId[i]
        s.flags[slot] = (s.flags[slot].toInt() or DELETED).toByte()
        slotOfId[i] = -1
        deleted++
        wastedChars += s.nameLen[slot]
        if (deleted > 4096 && deleted > s.count / 4) compact()
    }

    @Synchronized
    fun setBoost(id: Long, boost: Float) {
        val i = id.toInt()
        if (i < slotOfId.size && slotOfId[i] >= 0) store.boost[slotOfId[i]] = boost
    }

    @Synchronized
    fun setTaken(id: Long, taken: Long) {
        val i = id.toInt()
        if (i < slotOfId.size && slotOfId[i] >= 0) store.taken[slotOfId[i]] = taken
    }

    fun slotOf(id: Long): Int = id.toInt().let { if (it < slotOfId.size) slotOfId[it] else -1 }

    private fun grow(s: Store, cap: Int): Store {
        val n = Store(cap, 0)
        s.copyTo(n, s.count)
        n.count = s.count
        n.chars = s.chars
        n.charCount = s.charCount
        return n
    }

    /** Drops deleted slots and unused characters into fresh arrays. */
    private fun compact() {
        val s = store
        val live = s.count - deleted
        val n = Store(max(1024, live + live / 2), max(32 * 1024, s.charCount - wastedChars + 1024))
        var j = 0
        for (i in 0 until s.count) {
            if (s.flags[i].toInt() and DELETED != 0) continue
            n.ids[j] = s.ids[i]; n.folder[j] = s.folder[i]; n.mtime[j] = s.mtime[i]; n.size[j] = s.size[i]
            n.taken[j] = s.taken[i]; n.type[j] = s.type[i]; n.flags[j] = s.flags[i]; n.source[j] = s.source[i]
            n.vol[j] = s.vol[i]; n.boost[j] = s.boost[i]
            val len = s.nameLen[i].toInt()
            System.arraycopy(s.chars, s.nameStart[i], n.chars, n.charCount, len)
            n.nameStart[j] = n.charCount; n.nameLen[j] = len.toShort(); n.charCount += len
            slotOfId[s.ids[i]] = j
            j++
        }
        n.count = j
        deleted = 0
        wastedChars = 0
        store = n
    }

    private fun folderId(path: String): Int {
        folderIds[path]?.let { return it }
        val id = folderCount
        if (id == folders.size) {
            folders = folders.copyOf(id * 2)
            foldersFolded = foldersFolded.copyOf(id * 2)
        }
        folders[id] = path
        foldersFolded[id] = fold(path)
        folderIds[path] = id
        folderCount = id + 1
        return id
    }

    private fun volumeOf(path: String): Byte {
        for ((root, kind) in volumes) if (path.startsWith(root)) return kind.toByte()
        return 0
    }

    // ---- reading ------------------------------------------------------------------------------------------------

    /** What a search keeps; every field null/empty = no constraint. */
    class Criteria(
        val types: Int = 0,
        val after: Long? = null,
        val before: Long? = null,
        val minSize: Long? = null,
        val maxSize: Long? = null,
        val sources: Set<Int> = emptySet(),
        val volumes: Int = 0,
        val ids: Set<Int>? = null,
        /** Folded folder path prefix ("/storage/emulated/0/download"). */
        val within: String? = null,
        val extensions: Set<String> = emptySet(),
        val showHidden: Boolean = false,
        val downloadsOnly: Boolean = false,
    )

    fun folderOf(slot: Int, s: Store = store): String = folders[s.folder[slot]] ?: ""

    /** Name of a slot, folded (lower-case, no accents). */
    fun foldedName(slot: Int, s: Store = store): String = String(s.chars, s.nameStart[slot], s.nameLen[slot].toInt())

    /**
     * Instant search: database ids of the best [limit] slots matching every term of [terms] (folded) in their name or
     * folder, best first, with scores in 0.5..1. With no terms, the newest slots passing [c].
     */
    fun search(terms: List<String>, whole: String, c: Criteria, limit: Int, now: Long): List<Pair<Long, Float>> {
        val s = store
        val n = s.count
        val nf = folderCount
        val ff = foldersFolded
        // Per folder: within the scope? which terms does its path contain?
        val folderOk = if (c.within != null) BooleanArray(nf) { (ff[it] ?: "").let { f -> f == c.within || f.startsWith(c.within + "/") } } else null
        val folderTerms = IntArray(nf)
        if (terms.isNotEmpty()) for (f in 0 until nf) {
            val p = ff[f] ?: continue
            for (t in 0 until min(31, terms.size)) if (p.contains(terms[t])) folderTerms[f] = folderTerms[f] or (1 shl t)
        }
        val folderHidden = if (c.showHidden) null else hiddenFolders(nf, ff)
        val p = Prep(c, folderOk, folderHidden)
        val termChars = Array(terms.size) { terms[it].toCharArray() }
        val wholeChars = whole.toCharArray()
        val chunks = if (n < 20_000) 1 else THREADS
        val per = (n + chunks - 1) / chunks
        val tasks = (0 until chunks).map { k ->
            Callable {
                val top = TopK(limit)
                scan(s, k * per, min(n, (k + 1) * per), termChars, wholeChars, p, folderTerms, now, top)
                top
            }
        }
        val tops = if (chunks == 1) listOf(tasks[0].call()) else pool.invokeAll(tasks).map { it.get() }
        val merged = TopK(limit)
        for (t in tops) for (i in 0 until t.size) merged.offer(t.scores[i], t.slots[i])
        return merged.sorted().map { (score, slot) -> s.ids[slot].toLong() to score }
    }

    /** Folders whose path has a hidden part ("/."), cached until folders are added. */
    @Volatile private var hiddenCache: BooleanArray? = null
    private fun hiddenFolders(nf: Int, ff: Array<String?>): BooleanArray {
        hiddenCache?.let { if (it.size == nf) return it }
        return BooleanArray(nf) { (ff[it] ?: "").contains("/.") }.also { hiddenCache = it }
    }

    /** [Criteria] unboxed for the scan loop. */
    private class Prep(c: Criteria, val folderOk: BooleanArray?, val folderHidden: BooleanArray?) {
        val showHidden = c.showHidden
        val downloadsOnly = c.downloadsOnly
        val types = c.types
        val after = c.after ?: Long.MIN_VALUE
        val before = c.before ?: Long.MAX_VALUE
        val sized = c.minSize != null || c.maxSize != null
        val minSize = c.minSize ?: Long.MIN_VALUE
        val maxSize = c.maxSize ?: Long.MAX_VALUE
        val sources: BooleanArray? = if (c.sources.isEmpty()) null else BooleanArray(256).also { a -> c.sources.forEach { if (it in 0..255) a[it] = true } }
        val volumes = c.volumes
        val ids = c.ids
        val exts = c.extensions
    }

    private fun scan(
        s: Store, from: Int, to: Int, terms: Array<CharArray>, whole: CharArray, p: Prep,
        folderTerms: IntArray, now: Long, top: TopK,
    ) {
        val chars = s.chars
        val nt = terms.size
        val flags = s.flags; val folders = s.folder; val taken = s.taken; val mtime = s.mtime
        val nameStart = s.nameStart; val nameLen = s.nameLen; val boost = s.boost
        for (i in from until to) {
            if (!accepts(s, chars, i, p)) continue
            val tk = taken[i]
            val time = if (tk > 0) tk else mtime[i]
            val days = ((now - time) / DAY_MS).toInt().coerceIn(0, RECENCY.size - 1)

            var score: Float
            if (nt == 0) {
                // Newest first: map time into 0..1.
                score = (1.0 / (1.0 + max(0L, now - time) / DAY_MS.toDouble())).toFloat()
            } else {
                val start = nameStart[i]
                val len = nameLen[i].toInt()
                var sum = 0f
                val folder = folders[i]
                val fmask = if (folder < folderTerms.size) folderTerms[folder] else 0
                var t = 0
                var at0 = -1
                while (t < nt) {
                    val term = terms[t]
                    val at = indexOf(chars, start, len, term)
                    if (t == 0) at0 = at
                    sum += when {
                        at == 0 -> 1f
                        at > 0 -> if (isBoundary(chars[start + at - 1], term[0])) 0.85f else 0.6f
                        t < 31 && (fmask and (1 shl t)) != 0 -> 0.35f
                        else -> break
                    }
                    t++
                }
                if (t < nt) continue
                score = sum / nt
                if (whole.size > 1) {
                    val at = if (nt == 1) at0 else indexOf(chars, start, len, whole)
                    if (at == 0) {
                        // The whole name (without extension) is the query: best possible.
                        val restIsExt = len == whole.size || chars[start + whole.size] == '.' && lastDot(chars, start, len) == whole.size
                        score += if (restIsExt) 0.35f else 0.15f
                    } else if (at > 0) score += 0.05f
                }
                if (flags[i].toInt() and DIR != 0) score += 0.03f
                score += RECENCY[days]
                score += 0.2f * min(1f, boost[i] / 4f)
                score = 0.5f + 0.5f * min(1f, score / 1.6f)
            }
            top.offer(score, i)
        }
    }

    private fun accepts(s: Store, chars: CharArray, i: Int, p: Prep): Boolean {
        val fl = s.flags[i].toInt()
        if (fl and DELETED != 0) return false
        if (!p.showHidden && (fl and HIDDEN != 0)) return false
        if (p.downloadsOnly && (fl and DOWNLOAD == 0)) return false
        val folder = s.folder[i]
        val fh = p.folderHidden
        if (fh != null && folder < fh.size && fh[folder]) return false
        if (p.types != 0 && (p.types and (1 shl s.type[i].toInt())) == 0) return false
        val tk = s.taken[i]
        val time = if (tk > 0) tk else s.mtime[i]
        if (time < p.after || time >= p.before) return false
        if (p.sized && (fl and DIR != 0 || s.size[i] < p.minSize || s.size[i] > p.maxSize)) return false
        val src = p.sources
        if (src != null && !src[s.source[i].toInt() and 0xFF]) return false
        if (p.volumes != 0 && (p.volumes and (1 shl s.vol[i].toInt())) == 0) return false
        val fo = p.folderOk
        if (fo != null && (folder >= fo.size || !fo[folder])) return false
        if (p.ids != null && s.ids[i] !in p.ids) return false
        val start = s.nameStart[i]
        val len = s.nameLen[i].toInt()
        if (start + len > chars.size) return false
        if (p.exts.isNotEmpty() && !hasExtension(chars, start, len, p.exts)) return false
        return true
    }

    /** Whether the entry with database [id] passes [c] (for text and meaning matches). */
    fun accepts(id: Long, c: Criteria): Boolean {
        val s = store
        val slot = slotOf(id)
        if (slot < 0 || slot >= s.count) return false
        val folder = folders.getOrNull(s.folder[slot])?.let(::fold) ?: ""
        if (!c.showHidden && folder.contains("/.")) return false
        if (c.within != null && folder != c.within && !folder.startsWith(c.within + "/")) return false
        return accepts(s, s.chars, slot, Prep(c, null, null))
    }

    /** Slots of downloads (or of [c]) sorted newest first. */
    fun newest(c: Criteria, limit: Int, now: Long): List<Long> =
        search(emptyList(), "", c, limit, now).map { it.first }

    // ---- folding and helpers -----------------------------------------------------------------------------------

    companion object {
        const val DIR = 1
        const val DOWNLOAD = 2
        const val HIDDEN = 4
        const val DELETED = 8
        const val DAY_MS = 86_400_000L
        private val THREADS = max(1, min(4, Runtime.getRuntime().availableProcessors() - 1))
        private val pool = Executors.newFixedThreadPool(THREADS) { r ->
            Thread(r, "szf-search").apply { isDaemon = true; priority = Thread.MAX_PRIORITY - 1 }
        }

        private val sourceCodes: Map<String, Int> = Sources.all.withIndex().associate { (i, s) -> s.id to i + 1 }
        fun sourceCode(id: String?): Byte = (id?.let { sourceCodes[it] } ?: 0).toByte()
        fun sourceCodeOrZero(id: String): Int = sourceCodes[id] ?: 0
        fun sourceIdOf(code: Int): String? = if (code <= 0) null else Sources.all.getOrNull(code - 1)?.id

        fun typeMask(types: Collection<FileType>): Int = types.fold(0) { m, t -> m or (1 shl t.ordinal) }

        /** Lower case, Latin accents removed ("Été" → "ete"), full-width ASCII to ASCII. */
        fun fold(s: String): String {
            var plain = true
            for (ch in s) if (ch.code >= 0x80) { plain = false; break }
            if (plain) return s.lowercase()
            val sb = StringBuilder(s.length)
            for (ch in s) {
                val c = when (ch.code) {
                    in 0xFF01..0xFF5E -> (ch.code - 0xFEE0).toChar()
                    0x3000 -> ' '
                    else -> ch
                }
                if (c.code in 0xC0..0x24F) {
                    val d = Normalizer.normalize(c.toString(), Normalizer.Form.NFD)
                    sb.append(d[0].lowercaseChar())
                } else sb.append(c.lowercaseChar())
            }
            return sb.toString()
        }

        fun indexOf(chars: CharArray, start: Int, len: Int, term: CharArray): Int {
            val tl = term.size
            if (tl == 0) return 0
            val first = term[0]
            val last = len - tl
            var i = 0
            while (i <= last) {
                if (chars[start + i] == first) {
                    var j = 1
                    while (j < tl && chars[start + i + j] == term[j]) j++
                    if (j == tl) return i
                }
                i++
            }
            return -1
        }

        /** 0.15 · e^(−days/60): the recency bonus by age in days. */
        private val RECENCY = FloatArray(2048) { (0.15 * exp(-it / 60.0)).toFloat() }

        private fun lastDot(chars: CharArray, start: Int, len: Int): Int {
            for (k in len - 1 downTo 0) if (chars[start + k] == '.') return k
            return -1
        }

        private fun isBoundary(prev: Char, first: Char): Boolean =
            !prev.isLetterOrDigit() || (prev.isDigit() != first.isDigit()) || prev.code >= 0x2E80 || first.code >= 0x2E80

        private fun hasExtension(chars: CharArray, start: Int, len: Int, exts: Set<String>): Boolean {
            var dot = -1
            for (k in len - 1 downTo 1) if (chars[start + k] == '.') { dot = k; break }
            if (dot < 0) return false
            return String(chars, start + dot + 1, len - dot - 1) in exts
        }
    }
}

/** The best `k` (score, slot) pairs seen; a min-heap on score. */
internal class TopK(private val k: Int) {
    val scores = FloatArray(k)
    val slots = IntArray(k)
    var size = 0
        private set

    fun offer(score: Float, slot: Int) {
        if (k == 0) return
        if (size < k) {
            var i = size++
            scores[i] = score; slots[i] = slot
            while (i > 0) {
                val p = (i - 1) / 2
                if (scores[p] <= scores[i]) break
                swap(i, p); i = p
            }
        } else if (score > scores[0]) {
            scores[0] = score; slots[0] = slot
            var i = 0
            while (true) {
                val l = 2 * i + 1
                val r = l + 1
                var m = i
                if (l < size && scores[l] < scores[m]) m = l
                if (r < size && scores[r] < scores[m]) m = r
                if (m == i) break
                swap(i, m); i = m
            }
        }
    }

    private fun swap(a: Int, b: Int) {
        val s = scores[a]; scores[a] = scores[b]; scores[b] = s
        val t = slots[a]; slots[a] = slots[b]; slots[b] = t
    }

    fun sorted(): List<Pair<Float, Int>> = (0 until size).map { scores[it] to slots[it] }.sortedByDescending { it.first }
}
