package com.intuition.szfiles.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.feature.HomeSlots
import com.intuition.szfiles.core.vfs.Schemes
import com.intuition.szfiles.core.vfs.VPath

/**
 * The home: the four standard rows (Unified Download, Recent, Most used folders, Favorites) and any other rows
 * features register. Rows nobody provides are left out, except Unified Download, which explains itself.
 */
@Composable
fun HomeView(app: AppState) {
    val sections = remember { AppGraph.features.homeSections() }
    val byId = sections.associateBy { it.id }
    // Choosing files: the standard rows only (what features add is about other things).
    val extras = if (app.pick != null) emptyList() else sections.filter { it.id !in HomeSlots.ALL }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        item(key = HomeSlots.UNIFIED_DOWNLOAD) {
            val s = byId[HomeSlots.UNIFIED_DOWNLOAD]
            val all = s?.seeAll ?: VPath(Schemes.UNIFIED).takeIf { AppGraph.vfs.providerOrNull(it) != null }
            SectionHeader(s?.title ?: "Unified Download", all?.let { { app.open(it) } })
            if (s != null) s.content()
            else Text(
                "Files you download from any app show up here.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        for (slot in HomeSlots.ALL.drop(1)) {
            val s = byId[slot] ?: continue
            item(key = slot) { Section(app, s) }
        }
        for (s in extras) item(key = s.id) { Section(app, s) }
    }
}

/** A row with its header; the header is hidden while the row says it is empty. */
@Composable
private fun Section(app: AppState, s: com.intuition.szfiles.core.feature.HomeSection) {
    val empty = s.empty?.collectAsState()?.value ?: false
    if (!empty) SectionHeader(s.title, s.seeAll?.let { { app.open(it) } })
    s.content()
}

@Composable
private fun SectionHeader(title: String, onSeeAll: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().height(48.dp).padding(start = 16.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        if (onSeeAll != null) TextButton(onClick = onSeeAll) { Text("See all") }
    }
}

