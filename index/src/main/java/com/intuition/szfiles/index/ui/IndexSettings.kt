package com.intuition.szfiles.index.ui

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.index.Indexer
import com.intuition.szfiles.index.semantic.Semantic
import kotlinx.coroutines.launch
import java.text.NumberFormat

/** Settings › Search: what the index covers, search by meaning on/off, check everything again. */
@Composable
internal fun IndexSettings() {
    val status by Indexer.status.collectAsState()
    val semantic by Semantic.state.collectAsState()
    val on by remember { AppGraph.settings.flow(Semantic.enabled) }.collectAsState(initial = true)
    val scope = rememberCoroutineScope()
    val n = NumberFormat.getIntegerInstance()
    Column {
        ListItem(
            headlineContent = { Text("${n.format(status.files)} files and folders") },
            supportingContent = {
                Text(
                    when (status.phase) {
                        Indexer.Phase.WAITING_FOR_ACCESS -> "Waiting for access to your files"
                        Indexer.Phase.PAUSED -> "Paused while Battery Saver is on"
                        Indexer.Phase.IDLE -> if (status.walkedAt > 0) "Up to date. Last checked " +
                            DateUtils.getRelativeTimeSpanString(status.walkedAt).toString().lowercase() else "Up to date"
                        Indexer.Phase.READING_TEXT -> "Reading documents so search finds the words inside"
                        Indexer.Phase.EMBEDDING -> "Preparing search by meaning: ${n.format(status.withVectors)} files ready"
                        else -> "Looking through your files"
                    },
                )
            },
        )
        ListItem(
            headlineContent = { Text("Search by meaning") },
            supportingContent = {
                Text(
                    when {
                        !on -> "Finds files by what they are about, in English, Chinese and French"
                        semantic is Semantic.State.Downloading ->
                            "Downloading, ${((semantic as Semantic.State.Downloading).fraction * 100).toInt()} %"
                        semantic is Semantic.State.WaitingForWifi -> "Downloads once (110 MB) when you're on Wi-Fi"
                        semantic is Semantic.State.Failed -> "Couldn't download yet. It tries again when the app restarts."
                        else -> "Finds files by what they are about, in English, Chinese and French"
                    },
                )
            },
            trailingContent = {
                Switch(on, onCheckedChange = { v -> scope.launch { AppGraph.settings.set(Semantic.enabled, v) } })
            },
        )
        TextButton(
            onClick = { Indexer.scope.launch { Indexer.walkAll(); Indexer.afterChanges() } },
            modifier = Modifier.padding(horizontal = 8.dp),
        ) { Text("Check all files again") }
    }
}
