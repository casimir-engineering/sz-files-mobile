package com.intuition.szfiles.agents

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SmartToy
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.feature.BackgroundService
import com.intuition.szfiles.core.feature.Feature
import com.intuition.szfiles.core.feature.Overlay
import com.intuition.szfiles.core.feature.SettingsPage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Entry point of the `:agents` module: AI apps reaching the files, each approved on the phone (docs/AI-ACCESS.md). */
object AgentsFeature : Feature {
    override val id = "agents"
    const val PAGE_ID = "agents"

    override fun onStart(app: AppGraph) {
        Store.init(app.context)
    }

    override fun settingsPages() = listOf(
        SettingsPage(PAGE_ID, "AI access", order = 500, icon = Icons.Outlined.SmartToy,
            summary = "Which AI apps can use your files") { AiAccessPage() },
    )

    override fun overlays() = listOf(Overlay("agents/approval") { AgentsOverlay() })

    override fun services(): List<BackgroundService> = listOf(Service)

    /** Starts AI access after the first frame; it then runs whatever connection kinds are on. */
    private object Service : BackgroundService {
        override val id = "agents"
        private val _running = MutableStateFlow(false)
        override val running: StateFlow<Boolean> = _running
        override fun start(app: AppGraph) {
            AiAccess.start(app.context)
            _running.value = true
        }
        override fun stop() { _running.value = false }
    }
}
