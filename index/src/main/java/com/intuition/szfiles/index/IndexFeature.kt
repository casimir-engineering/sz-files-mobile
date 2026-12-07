package com.intuition.szfiles.index

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ManageSearch
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.feature.BackgroundService
import com.intuition.szfiles.core.feature.Feature
import com.intuition.szfiles.core.feature.HomeSection
import com.intuition.szfiles.core.feature.HomeSlots
import com.intuition.szfiles.core.feature.SearchSource
import com.intuition.szfiles.core.feature.SettingsPage
import com.intuition.szfiles.core.search.QueryInterpreters
import com.intuition.szfiles.core.usage.Usage
import com.intuition.szfiles.core.vfs.Location
import com.intuition.szfiles.core.vfs.Schemes
import com.intuition.szfiles.core.vfs.VPath
import com.intuition.szfiles.index.ui.DownloadsRow
import com.intuition.szfiles.index.ui.FavoritesRow
import com.intuition.szfiles.index.ui.IndexSettings
import com.intuition.szfiles.index.ui.MostUsedRow
import com.intuition.szfiles.index.ui.RecentRow
import com.intuition.szfiles.index.ui.RowsEmpty
import com.intuition.szfiles.core.vfs.FolderSnapshots
import com.intuition.szfiles.core.search.SourceApps
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The index: every local file in a database and in memory for instant search, the Unified Download
 * (`unified:///`), Recent (`recent:///`), Most used folders, Favorites, search with filters from words and search
 * by meaning. See docs/INDEX.md.
 */
object IndexFeature : Feature {
    override val id = "index"

    override fun onStart(app: AppGraph) {
        // Registered before :local's start, so its fallback Recent provider stays out.
        app.vfs.register(UnifiedProvider())
        app.vfs.register(RecentProvider())
        app.vfs.publishLocations(
            id, listOf(Location("virtual:unified", UNIFIED_LABEL, VPath(Schemes.UNIFIED), Location.Kind.VIRTUAL)),
        )
        QueryInterpreters.current = QueryParser
        Usage.sink = UsageStore
        FolderSnapshots.source = Views::folder
        SourceApps.known = Views::sourceApps
    }

    override fun homeSections() = listOf(
        HomeSection(HomeSlots.UNIFIED_DOWNLOAD, UNIFIED_LABEL, HomeSlots.UNIFIED_DOWNLOAD_ORDER, VPath(Schemes.UNIFIED)) { DownloadsRow() },
        HomeSection(HomeSlots.RECENT, "Recent", HomeSlots.RECENT_ORDER, VPath(Schemes.RECENT), RowsEmpty.recent) { RecentRow() },
        HomeSection(HomeSlots.MOST_USED, "Most used folders", HomeSlots.MOST_USED_ORDER, null, RowsEmpty.mostUsed) { MostUsedRow() },
        HomeSection(HomeSlots.FAVORITES, "Favorites", HomeSlots.FAVORITES_ORDER, VPath(Schemes.STARRED), RowsEmpty.favorites) { FavoritesRow() },
    )

    override fun searchSources(): List<SearchSource> = listOf(IndexSearch)

    override fun settingsPages() = listOf(
        SettingsPage("index", "Search", 200, Icons.Rounded.ManageSearch, "What search covers, search by meaning") { IndexSettings() },
    )

    override fun services(): List<BackgroundService> = listOf(IndexService)

    private object IndexService : BackgroundService {
        override val id = "index"
        private val _running = MutableStateFlow(false)
        override val running: StateFlow<Boolean> = _running

        override fun start(app: AppGraph) {
            Indexer.start(app)
            _running.value = true
        }

        override fun stop() {}
    }
}
