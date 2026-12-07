package com.intuition.szfiles.ui

import com.intuition.szfiles.core.ui.*

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.system.Os
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.ops.ArchiveFormat
import com.intuition.szfiles.core.ops.ConflictChoice
import com.intuition.szfiles.core.ops.ConflictResolution
import com.intuition.szfiles.core.vfs.FileEntry
import com.intuition.szfiles.ui.preview.FileThumb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

/** Shows [AppState.dialog] and the conflict question. */
@Composable
fun Dialogs(app: AppState) {
    app.conflict?.let { ConflictDialog(it) }
    when (val d = app.dialog) {
        null -> {}
        is DialogState.Rename -> NameDialog(
            title = "Rename", initial = d.entry.name, confirm = "Rename", selectStem = !d.entry.isDir,
            onDismiss = { app.dialog = null },
        ) { app.dialog = null; app.rename(d.entry, it) }
        is DialogState.NewItem -> NameDialog(
            title = if (d.folder) "New folder" else "New file", initial = if (d.folder) "New folder" else "New file.txt",
            confirm = "Create", selectStem = !d.folder, onDismiss = { app.dialog = null },
        ) { app.dialog = null; app.create(d.dir, it, d.folder) }
        is DialogState.BatchRename -> BatchRenameSheet(app, d.entries)
        is DialogState.Compress -> CompressDialog(app, d)
        is DialogState.DeleteForGood -> SzAlertDialog(
            onDismissRequest = { app.dialog = null },
            title = { Text(if (d.entries.size == 1) "Delete “${d.entries[0].name}” for good?" else "Delete ${d.entries.size} items for good?") },
            text = { Text(if (d.entries.size == 1) "It can't be recovered." else "These can't be recovered.") },
            dismissButton = { TextButton(onClick = { app.dialog = null }) { Text("Cancel") } },
            confirmButton = {
                Button(onClick = { app.dialog = null; app.deleteForGood(d.entries) },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)) { Text("Delete") }
            },
        )
        DialogState.EmptyTrash -> SzAlertDialog(
            onDismissRequest = { app.dialog = null },
            title = { Text("Empty the Trash?") },
            text = { Text("Everything in it is deleted for good.") },
            dismissButton = { TextButton(onClick = { app.dialog = null }) { Text("Cancel") } },
            confirmButton = {
                Button(onClick = { app.dialog = null; app.emptyTrash() },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)) { Text("Empty Trash") }
            },
        )
        is DialogState.Properties -> PropertiesSheet(app, d.entry)
        is DialogState.Password -> {
            var pw by remember { mutableStateOf("") }
            SzAlertDialog(
                onDismissRequest = { app.dialog = null },
                title = { Text("“${d.archive.name}” is locked") },
                text = {
                    OutlinedTextField(pw, { pw = it }, label = { Text("Password") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                },
                dismissButton = { TextButton(onClick = { app.dialog = null }) { Text("Cancel") } },
                confirmButton = { Button(onClick = { app.dialog = null; app.extract(d.archive, d.dir, pw.toCharArray()) }, enabled = pw.isNotEmpty()) { Text("Extract") } },
            )
        }
        DialogState.Operations -> OperationsSheet(app)
    }
}

@Composable
private fun NameDialog(title: String, initial: String, confirm: String, selectStem: Boolean, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    val dot = initial.lastIndexOf('.').takeIf { selectStem && it > 0 } ?: initial.length
    var v by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, dot))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val name = v.text.trim()
    val bad = name.isEmpty() || '/' in name || name == "." || name == ".."
    SzAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(v, { v = it }, singleLine = true, modifier = Modifier.focusRequester(focus).enterSubmits { if (!bad) onOk(name) },
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Done),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { if (!bad) onOk(name) }),
                isError = '/' in name, supportingText = if ('/' in name) { { Text("Names can't contain “/”") } } else null)
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        confirmButton = { Button(onClick = { onOk(name) }, enabled = !bad) { Text(confirm) } },
    )
}

@Composable
private fun CompressDialog(app: AppState, d: DialogState.Compress) {
    val base = if (d.entries.size == 1) d.entries[0].name.substringBeforeLast('.').ifEmpty { d.entries[0].name } else "Archive"
    var name by remember { mutableStateOf(base) }
    var format by remember { mutableStateOf(ArchiveFormat.ZIP) }
    SzAlertDialog(
        onDismissRequest = { app.dialog = null },
        title = { Text("Compress ${if (d.entries.size == 1) "“${d.entries[0].name}”" else "${d.entries.size} items"}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") },
                    modifier = Modifier.enterSubmits { if (name.isNotBlank() && '/' !in name) { app.dialog = null; app.compress(d.entries, d.dir, name.trim(), format) } },
                    suffix = { Text(".${format.extension}") })
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    ArchiveFormat.entries.forEachIndexed { i, f ->
                        SegmentedButton(format == f, { format = f }, SegmentedButtonDefaults.itemShape(i, ArchiveFormat.entries.size)) { Text(f.extension) }
                    }
                }
            }
        },
        dismissButton = { TextButton(onClick = { app.dialog = null }) { Text("Cancel") } },
        confirmButton = {
            Button(onClick = { app.dialog = null; app.compress(d.entries, d.dir, name.trim(), format) },
                enabled = name.isNotBlank() && '/' !in name) { Text("Compress") }
        },
    )
}

/** Replace / Skip / Keep both, with "Do the same for the others". */
@Composable
private fun ConflictDialog(pc: PendingConflict) {
    val c = pc.conflict
    var all by remember(pc) { mutableStateOf(false) }
    val folder = c.source.isDir && c.existing.isDir
    val total = c.job.progress.value.itemsTotal
    fun answer(choice: ConflictChoice) { pc.answer.complete(ConflictResolution(choice, all)) }
    SzAlertDialog(
        onDismissRequest = {},
        title = { Text(if (folder) "Merge “${c.source.name}” with the folder already there?" else "Replace “${c.source.name}”?") },
        text = {
            Column {
                CompareRow(c.existing, "Already in ${c.existing.path.parent?.let { placeLabel(it) } ?: "this folder"}", c.existing.mtime >= c.source.mtime)
                CompareRow(c.source, "The one you're ${if (c.job.request is com.intuition.szfiles.core.ops.JobRequest.Move) "moving" else "copying"}", c.source.mtime > c.existing.mtime)
                if (total != 1) Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp)
                        .toggleable(all, role = androidx.compose.ui.semantics.Role.Checkbox) { all = it },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(all, null); Spacer(Modifier.width(12.dp))
                    Text("Do the same for the others", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                }
            }
        },
        confirmButton = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { answer(ConflictChoice.KEEP_BOTH) }, Modifier.fillMaxWidth()) { Text("Keep both") }
                OutlinedButton(onClick = { answer(ConflictChoice.REPLACE) }, Modifier.fillMaxWidth()) { Text(if (folder) "Merge" else "Replace") }
                TextButton(onClick = { answer(ConflictChoice.SKIP) }, Modifier.fillMaxWidth()) { Text("Skip") }
                TextButton(onClick = { answer(ConflictChoice.CANCEL) }, Modifier.fillMaxWidth()) {
                    Text(if (c.job.request is com.intuition.szfiles.core.ops.JobRequest.Move) "Stop moving" else "Stop copying")
                }
            }
        },
    )
}

@Composable
private fun CompareRow(e: FileEntry, label: String, newer: Boolean) {
    Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
        FileThumb(e, 40.dp)
        Spacer(Modifier.width(12.dp))
        Column {
            Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOf(Fmt.size(e.size), Fmt.fullDate(e.mtime)).filter { it.isNotEmpty() }.joinToString(" · "),
                style = SzType.meta.copy(fontWeight = if (newer) androidx.compose.ui.text.font.FontWeight.Medium else null),
                color = if (newer) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Pattern with numbering, or find and replace; live preview (DESIGN.md § 18). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BatchRenameSheet(app: AppState, entries: List<FileEntry>) {
    var mode by remember { mutableIntStateOf(0) }
    var pattern by remember { mutableStateOf("Photo [N]") }
    var start by remember { mutableStateOf("1") }
    var find by remember { mutableStateOf("") }
    var replace by remember { mutableStateOf("") }
    val sorted = remember(entries) { entries.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }) }
    val width = sorted.size.toString().length
    val renames = sorted.mapIndexed { i, e ->
        val ext = if (e.isDir || e.extension.isEmpty()) "" else "." + e.name.substringAfterLast('.')
        val stem = e.name.removeSuffix(ext)
        val n = (start.toIntOrNull() ?: 1) + i
        val newName = if (mode == 0) {
            pattern.replace("[N]", n.toString().padStart(width, '0')).replace("[NAME]", stem) + ext
        } else if (find.isEmpty()) e.name else e.name.replace(find, replace)
        e to newName
    }
    val dup = renames.map { it.second }.toSet().size != renames.size || renames.any { it.second.isBlank() || '/' in it.second }
    SzSheet(onDismissRequest = { app.dialog = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 24.dp).navigationBarsPadding()) {
            Text("Rename ${entries.size} items", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 8.dp))
            Spacer(Modifier.height(16.dp))
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(mode == 0, { mode = 0 }, SegmentedButtonDefaults.itemShape(0, 2)) { Text("Pattern") }
                SegmentedButton(mode == 1, { mode = 1 }, SegmentedButtonDefaults.itemShape(1, 2)) { Text("Find and replace") }
            }
            Spacer(Modifier.height(12.dp))
            if (mode == 0) {
                OutlinedTextField(pattern, { pattern = it }, label = { Text("New name") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    supportingText = { Text("[N] is the number, [NAME] the old name") })
                OutlinedTextField(start, { start = it.filter(Char::isDigit) }, label = { Text("First number") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            } else {
                OutlinedTextField(find, { find = it }, label = { Text("Find") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(replace, { replace = it }, label = { Text("Replace with") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(12.dp))
            LazyColumn(Modifier.heightIn(max = 240.dp)) {
                items(renames, key = { it.first.path.toString() }) { (e, n) ->
                    Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(e.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.MiddleEllipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.padding(horizontal = 8.dp).size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(n, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
                            color = if (n != e.name) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
            if (dup) Text("Two items would get the same name", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(12.dp))
            Button(onClick = { app.dialog = null; app.batchRename(renames.map { it.first.path to it.second }) },
                enabled = !dup, modifier = Modifier.fillMaxWidth()) { Text("Rename ${entries.size} items") }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OperationsSheet(app: AppState) {
    val jobs by AppGraph.fileOps.jobs.collectAsState()
    SzSheet(onDismissRequest = { app.dialog = null }) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
            Text("Operations", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            if (jobs.isEmpty()) Text("Nothing is running.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn { items(jobs.reversed(), key = { it.id }) { JobBlock(it) } }
        }
    }
}

/** Properties: size counted live, where, dates, permissions, checksums, open with (DESIGN.md § 18). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PropertiesSheet(app: AppState, e: FileEntry) {
    val ctx = LocalContext.current
    val local = e.path.localPath
    var bytes by remember { mutableLongStateOf(if (e.isDir) 0 else e.size) }
    var items by remember { mutableIntStateOf(0) }
    var counting by remember { mutableStateOf(e.isDir) }
    LaunchedEffect(e.path) {
        if (!e.isDir) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            if (local != null) {
                val stack = ArrayDeque<File>().apply { add(File(local)) }
                var b = 0L; var n = 0; var last = 0L
                while (stack.isNotEmpty() && isActive) {
                    val kids = stack.removeLast().listFiles() ?: continue
                    for (k in kids) {
                        n++
                        if (k.isDirectory && !Files.isSymbolicLink(k.toPath())) stack.add(k) else b += k.length()
                    }
                    val now = System.currentTimeMillis()
                    if (now - last > 100) { bytes = b; items = n; last = now }
                }
                bytes = b; items = n
            } else {
                runCatching { AppGraph.vfs.provider(e.path).listAll(e.path) }.getOrNull()?.let { l -> items = l.size; bytes = l.sumOf { maxOf(0, it.size) } }
            }
        }
        counting = false
    }
    val attrs = remember(e.path) {
        local?.let { runCatching { Files.readAttributes(File(it).toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS) }.getOrNull() }
    }
    val mode = remember(e.path) { local?.let { runCatching { Os.stat(it).st_mode }.getOrNull() } }
    val volume = remember(e.path) { AppGraph.vfs.locationOf(e.path)?.takeIf { it.root == e.path } }
    var sums by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var summing by remember { mutableStateOf(false) }

    SzSheet(onDismissRequest = { app.dialog = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FileThumb(e, 96.dp, shape = RoundedCornerShape(12.dp))
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    SelectionContainer { Text(e.name.ifEmpty { placeLabel(e.path) }, style = MaterialTheme.typography.titleMedium, maxLines = 2) }
                    Text(FileKind.of(e).label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (local != null && !e.path.isRoot) IconButton(onClick = { app.dialog = DialogState.Rename(e) }) { Icon(Icons.Outlined.Edit, "Rename") }
            }
            Spacer(Modifier.height(16.dp))
            Group {
                if (volume != null && volume.totalBytes > 0) {
                    Prop("Used", "${Fmt.size(volume.totalBytes - volume.freeBytes)} of ${Fmt.size(volume.totalBytes)}")
                    Prop("Free", Fmt.size(volume.freeBytes))
                } else {
                    Prop("Size", if (e.isDir) "${Fmt.size(bytes)} · ${Fmt.count(items)}" + if (counting) " …" else ""
                    else "${Fmt.size(bytes)} (${"%,d".format(bytes)} bytes)")
                }
                e.path.parent?.let { parent ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { app.dialog = null; app.open(parent) }, verticalAlignment = Alignment.CenterVertically) {
                        Text("Where", Modifier.width(112.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                        Text(readablePath(parent), style = SzType.path, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Group {
                Prop("Modified", Fmt.fullDate(e.mtime))
                attrs?.creationTime()?.toMillis()?.takeIf { it > 0 && it != e.mtime }?.let { Prop("Created", Fmt.fullDate(it)) }
                attrs?.lastAccessTime()?.toMillis()?.takeIf { it > 0 && it != e.mtime }?.let { Prop("Opened", Fmt.fullDate(it)) }
            }
            if (mode != null) {
                Spacer(Modifier.height(12.dp))
                Group {
                    val f = File(local!!)
                    Prop("You can", listOfNotNull(if (f.canRead()) "read" else null, if (f.canWrite()) "change" else null).joinToString(" and ").ifEmpty { "only see it" })
                    Prop("Permissions", permString(mode, e.isDir))
                }
            }
            if (!e.isDir && local != null) {
                Spacer(Modifier.height(12.dp))
                Group {
                    val s = sums
                    when {
                        s != null -> s.forEach { (algo, hex) ->
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(algo, Modifier.width(80.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                                SelectionContainer(Modifier.weight(1f)) { Text(hex, style = SzType.path) }
                                IconButton(onClick = {
                                    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(algo, hex))
                                }) { Icon(Icons.Outlined.ContentCopy, "Copy $algo", Modifier.size(20.dp)) }
                            }
                        }
                        summing -> Row(Modifier.height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp); Spacer(Modifier.width(12.dp)); Text("Computing checksums…")
                        }
                        else -> TextButton(onClick = { summing = true }) { Text("Show checksums") }
                    }
                }
                if (summing && sums == null) LaunchedEffect(Unit) { sums = withContext(Dispatchers.IO) { checksums(File(local)) } }
                Spacer(Modifier.height(12.dp))
                Group {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Open with", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = { app.dialog = null; app.launchFile(e, chooser = true) }) { Text("Choose app") }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Group(content: @Composable () -> Unit) {
    SzGroup(Modifier) { Column(Modifier.padding(horizontal = 16.dp)) { content() } }
}

@Composable
private fun Prop(label: String, value: String) {
    if (value.isEmpty()) return
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(112.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"))
    }
}

private fun permString(mode: Int, dir: Boolean): String {
    val chars = "rwxrwxrwx"
    val sb = StringBuilder(if (dir) "d" else "-")
    for (i in 0 until 9) sb.append(if (mode and (1 shl (8 - i)) != 0) chars[i] else '-')
    return sb.toString()
}

private fun checksums(f: File): List<Pair<String, String>> {
    val algos = listOf("MD5", "SHA-1", "SHA-256").map { it to MessageDigest.getInstance(it) }
    f.inputStream().use { input ->
        val buf = ByteArray(1 shl 20)
        while (true) {
            val n = input.read(buf); if (n < 0) break
            algos.forEach { it.second.update(buf, 0, n) }
        }
    }
    return algos.map { (name, md) -> name to md.digest().joinToString("") { "%02x".format(it) } }
}


/** A hardware Enter key in a single-line field does what the dialog's main button does. */
fun Modifier.enterSubmits(action: () -> Unit): Modifier = onPreviewKeyEvent {
    if ((it.key == androidx.compose.ui.input.key.Key.Enter || it.key == androidx.compose.ui.input.key.Key.NumPadEnter) &&
        it.type == androidx.compose.ui.input.key.KeyEventType.KeyDown) { action(); true } else false
}
