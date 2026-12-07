package com.intuition.szfiles.index

import android.util.Log
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.feature.SearchFilters
import com.intuition.szfiles.core.feature.SearchHit
import com.intuition.szfiles.core.feature.SearchQuery
import com.intuition.szfiles.core.feature.SearchSource
import com.intuition.szfiles.core.settings.CoreSettings
import com.intuition.szfiles.core.vfs.FileEntry
import com.intuition.szfiles.core.vfs.Schemes
import com.intuition.szfiles.core.vfs.VPath
import com.intuition.szfiles.index.semantic.Semantic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/**
 * Search over the index. Emits up to three times per query:
 * 1. at once: name and folder matches from memory ([NameIndex], every keystroke), words turned into filters;
 * 2. right after: text matches inside documents and photo places (FTS5 trigram, 3+ characters);
 * 3. ~100 ms later, if the person stopped typing: related files by meaning, with [SearchHit.sourceId]
 *    [RELATED] and lower scores so they sort after everything else.
 */
internal object IndexSearch : SearchSource {
    override val id = "index"
    const val RELATED = "index.related"

    override fun search(query: SearchQuery): Flow<List<SearchHit>> = flow {
        Indexer.awaitReady()
        val t0 = System.nanoTime()
        val now = System.currentTimeMillis()
        val iq = QueryParser.interpret(query.text, now)
        val f = merge(query.filters, iq.filters)
        val showHidden = AppGraph.settings.flow(CoreSettings.showHidden).first()
        val crit0 = criteria(f, iq.extensions, query.within, showHidden)
        val rest = iq.rest
        val folded = NameIndex.fold(rest)
        val terms = folded.split(' ').filter { it.isNotEmpty() }
        val names = Indexer.names

        // 1. names
        var crit = crit0
        var ranked = names.search(terms, folded, crit, query.limit, now)
        if (ranked.isEmpty() && query.filters.modifiedAfter == null && isBareMonth(iq, f)) {
            // "photos de juin" with nothing from the last June: the June before, and so on.
            for (back in 1..10) {
                val c = java.util.Calendar.getInstance()
                c.timeInMillis = f.modifiedAfter!!; c.add(java.util.Calendar.YEAR, -back); val a = c.timeInMillis
                c.timeInMillis = f.modifiedBefore!!; c.add(java.util.Calendar.YEAR, -back); val b = c.timeInMillis
                crit = criteria(f.copy(modifiedAfter = a, modifiedBefore = b), iq.extensions, query.within, showHidden)
                ranked = names.search(terms, folded, crit, query.limit, now)
                if (ranked.isNotEmpty()) break
            }
        }
        if (iq.spans.isNotEmpty() && query.text.isNotBlank()) {
            // The words may have been meant literally ("edge detection.pdf"): also match them as a name, ranked lower.
            val whole = NameIndex.fold(query.text.trim())
            val literal = names.search(whole.split(' ').filter { it.isNotEmpty() }, whole,
                criteria(query.filters, emptySet(), query.within, showHidden), 50, now)
            val have = ranked.mapTo(HashSet()) { it.first }
            ranked = ranked + literal.filter { it.first !in have }.map { it.first to (0.5f + (it.second - 0.5f) * 0.5f) }
        }
        val scoreOf = ranked.toMap()
        val hits = Entries.load(ranked.map { it.first })
            .map { (id, e) -> SearchHit(e, scoreOf.getValue(id), IndexSearch.id, null) }
            .sortedByDescending { it.score }
        if (AppGraph.isDebugBuild) Log.d("SzIndex", "instant \"${query.text}\": ${hits.size} hits in ${(System.nanoTime() - t0) / 1000} µs")
        emit(hits)
        val shown = hits.mapTo(HashSet()) { it.entry.path }
        var all = hits

        // 2. text inside files
        val len = rest.trim().codePointCount(0, rest.trim().length)
        if (len >= 3 || len == 2 && rest.trim().all { it.code >= 0x2E80 }) {
            val ids = Indexer.db.textMatches(rest.trim(), 200).filter { names.accepts(it, crit) }.take(60)
            val text = Entries.load(ids).filter { it.second.path !in shown }.mapIndexed { k, (_, e) ->
                SearchHit(e, 0.49f - k * 0.0005f, id, Entries.snippet(e))
            }
            if (text.isNotEmpty()) {
                all = all + text
                shown += text.map { it.entry.path }
                emit(all)
            }
        }

        // 3. related by meaning, once typing pauses
        if (Semantic.ready && rest.isNotBlank()) {
            delay(100)
            val near = Semantic.search(rest, 40) { id -> names.accepts(id.toLong(), crit) }
            if (near.isNotEmpty()) {
                val best = near.first().second
                val keep = near.filter { it.second >= best - 0.06f }.take(15)
                val related = Entries.load(keep.map { it.first }).filter { it.second.path !in shown }.map { (id, e) ->
                    val cos = keep.first { it.first == id }.second
                    SearchHit(e, 0.1f + 0.3f * cos.coerceIn(0f, 1f), RELATED, null)
                }
                if (related.isNotEmpty()) emit(all + related)
            }
        }
    }.flowOn(Dispatchers.Default)

    /** The words named a month without a year ("juin", "6月"). */
    private fun isBareMonth(iq: com.intuition.szfiles.core.search.InterpretedQuery, f: SearchFilters): Boolean {
        val a = f.modifiedAfter ?: return false
        val b = f.modifiedBefore ?: return false
        val days = (b - a) / NameIndex.DAY_MS
        return days in 27..32 && iq.spans.any { it.chip == com.intuition.szfiles.core.search.FilterSpan.Chip.DATE && it.label.none(Char::isDigit) } &&
            !iq.text.contains(Regex("(19|20)\\d\\d"))
    }

    /** Explicit chips win over words; words fill what the chips leave open. */
    private fun merge(a: SearchFilters, b: SearchFilters) = SearchFilters(
        types = a.types + b.types,
        modifiedAfter = a.modifiedAfter ?: b.modifiedAfter,
        modifiedBefore = a.modifiedBefore ?: b.modifiedBefore,
        minSize = a.minSize ?: b.minSize,
        maxSize = a.maxSize ?: b.maxSize,
        locationKinds = a.locationKinds + b.locationKinds,
        sourceApps = a.sourceApps + b.sourceApps,
        starredOnly = a.starredOnly || b.starredOnly,
    )

    suspend fun criteria(f: SearchFilters, exts: Set<String>, within: VPath?, showHidden: Boolean): NameIndex.Criteria {
        val starredIds = if (f.starredOnly) {
            AppGraph.settings.flow(CoreSettings.starred).first().mapNotNull { s ->
                VPath.parse(s)?.localPath?.let { Indexer.db.idByPath(it)?.toInt() }
            }.toSet()
        } else null
        val sources = f.sourceApps.mapNotNull { Sources.bySourcePackage(it)?.id }.map { NameIndex.sourceCodeOrZero(it) }.toSet()
        return NameIndex.Criteria(
            types = NameIndex.typeMask(f.types),
            after = f.modifiedAfter, before = f.modifiedBefore, minSize = f.minSize, maxSize = f.maxSize,
            sources = if (f.sourceApps.isNotEmpty() && sources.isEmpty()) setOf(-1) else sources,
            volumes = f.locationKinds.fold(0) { m, k -> m or (1 shl k.ordinal) },
            ids = starredIds,
            within = within?.takeIf { it.scheme == Schemes.FILE }?.let { NameIndex.fold(it.path) },
            extensions = exts,
            showHidden = showHidden,
        )
    }
}

/** Turns index ids into [FileEntry]s (one query for a whole result page). */
internal object Entries {
    fun load(ids: List<Long>): List<Pair<Long, FileEntry>> {
        if (ids.isEmpty()) return emptyList()
        val byId = HashMap<Long, FileEntry>(ids.size * 2)
        for (chunk in ids.chunked(500)) {
            Indexer.db.query(
                "SELECT id, path, name, is_dir, size, mtime, mime, source, owner, hidden, snippet FROM files WHERE id IN (${chunk.joinToString(",")})",
            ) { c ->
                val isDir = c.getLong(3) != 0L
                val extras = c.textOrNull(10)?.let { mapOf("snippet" to it) } ?: emptyMap()
                byId[c.getLong(0)] = FileEntry(
                    path = VPath.file(c.getText(1)), isDir = isDir, name = c.getText(2),
                    size = if (isDir) -1 else c.getLong(4), mtime = c.getLong(5), mime = c.textOrNull(6),
                    hidden = c.getLong(9) != 0L, sourceApp = Sources.packageFor(c.textOrNull(7), c.textOrNull(8)),
                    extras = extras,
                )
            }
        }
        return ids.mapNotNull { id -> byId[id]?.let { id to it } }
    }

    fun snippet(e: FileEntry): String? = e.extras["snippet"]?.take(140)
}
