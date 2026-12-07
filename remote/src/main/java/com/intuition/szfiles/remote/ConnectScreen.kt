package com.intuition.szfiles.remote

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.NoteAdd
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.intuition.szfiles.core.feature.LocalNavigator
import com.intuition.szfiles.core.vfs.VfsException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import com.intuition.szfiles.core.ui.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow

/** Apps whose document provider shares single files only, never folders. */
private val FILES_ONLY_APPS = setOf("com.google.android.apps.docs", "com.google.android.apps.photos")

/** Cloud apps that may come preinstalled (system apps are otherwise left out: they are the phone's own pickers). */
private val KNOWN_CLOUD_APPS = FILES_ONLY_APPS + setOf(
    "com.microsoft.skydrive", "com.dropbox.android", "com.box.android", "com.nextcloud.client", "com.owncloud.android",
    "mega.privacy.android.app", "com.pcloud.pcloud", "com.synology.dsdrive", "com.amazon.drive",
)

private data class CloudApp(val label: String, val packageName: String, val foldersOk: Boolean)

/** "Connect to server": address, type, sign-in, remember; cloud apps on the phone below. [arg]: URL or `edit:<id>`. */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun ConnectScreen(arg: String) {
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val editing = remember(arg) { arg.removePrefix("edit:").takeIf { arg.startsWith("edit:") }?.let { ServerStore.get(it) } }

    var address by rememberSaveable { mutableStateOf(editing?.address ?: arg.takeIf { !arg.startsWith("edit:") } ?: "") }
    var type by rememberSaveable {
        mutableStateOf(editing?.type ?: Addresses.parse(address, null)?.type)
    }
    var user by rememberSaveable { mutableStateOf(editing?.user ?: Addresses.parse(address, null)?.user ?: "") }
    var password by rememberSaveable { mutableStateOf(editing?.password ?: "") }
    var keyText by rememberSaveable { mutableStateOf(editing?.privateKey) }
    var keyName by rememberSaveable { mutableStateOf(editing?.keyName) }
    var remember by rememberSaveable { mutableStateOf(editing?.remember ?: true) }
    var name by rememberSaveable { mutableStateOf(editing?.name ?: "") }
    var busy by remember { mutableStateOf(false) }
    var pendingId by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    val parsed = Addresses.parse(address, type)
    val effectiveType = parsed?.type ?: type
    val canConnect = parsed != null && effectiveType != null && effectiveType != ServerType.NEXTCLOUD && !busy

    fun onAddress(v: String) {
        address = v
        error = null
        val p = Addresses.parse(v, type)
        if (p?.type != null && !(type == ServerType.NEXTCLOUD && p.type == ServerType.WEBDAV)) type = p.type
        if (p != null && p.user.isNotEmpty()) user = p.user
    }

    fun chooseType(t: ServerType) {
        val secure = Addresses.parse(address, type)?.secure ?: true
        val rest = address.substringAfter("://", address)
        address = Addresses.prefix(t, secure) + rest
        type = t
        error = null
    }

    fun connect() {
        val p = Addresses.parse(address, type) ?: return
        val t = p.type ?: type ?: return
        val server = Server(
            id = editing?.id ?: UUID.randomUUID().toString(), type = t, host = p.host, port = p.port,
            user = user.trim().ifEmpty { p.user }, path = p.path, name = name.trim(), secure = p.secure,
            password = password.ifEmpty { null }, privateKey = if (t == ServerType.SFTP) keyText else null,
            keyName = if (t == ServerType.SFTP) keyName else null, remember = remember,
        )
        busy = true
        error = null
        pendingId = server.id
        scope.launch {
            Prompts.connectingKey = server.key
            val previous = editing
            ServerStore.put(server, save = false)
            try {
                Remote.disconnect(server)
                previous?.let { if (it.key != server.key) Remote.disconnect(it) }
                Remote.providerFor(t).listAll(server.start)
                ServerStore.put(server)
                if (previous != null && previous.remember && !server.remember) ServerStore.remove(previous.id)
                nav.back()
                nav.open(server.start)
            } catch (e: VfsException) {
                if (previous != null) ServerStore.put(previous, save = false) else ServerStore.remove(server.id)
                error = message(e, server)
            } finally {
                Prompts.connectingKey = null
                busy = false
            }
        }
    }

    // Key file for SFTP.
    val keyPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val (n, text) = withContext(Dispatchers.IO) {
                val cr = context.contentResolver
                val n = cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
                n to runCatching { cr.openInputStream(uri)!!.use { it.readBytes().take(256 * 1024).toByteArray() }.decodeToString() }.getOrNull()
            }
            if (text != null && text.contains("PRIVATE KEY")) {
                keyText = text; keyName = n ?: "key"; error = null
            } else error = "That file isn't a private key."
        }
    }
    // Cloud apps: a folder (tree) or single files.
    val treePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scope.launch {
            RemoteFeature.saf.addGrant(uri, write = true)
            nav.back()
            nav.open(SafTree(uri, "").root)
        }
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) scope.launch {
            for (u in uris) RemoteFeature.saf.addGrant(u, write = false)
            nav.back()
            nav.open(SafProvider.PICKED_ROOT)
        }
    }
    val cloudApps = remember {
        val pm = context.packageManager
        pm.queryIntentContentProviders(Intent(DocumentsContract.PROVIDER_INTERFACE), 0)
            .mapNotNull { it.providerInfo }
            .filter {
                val system = (it.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
                it.packageName != context.packageName && (!system || it.packageName in KNOWN_CLOUD_APPS)
            }
            .distinctBy { it.packageName }
            .map { CloudApp(it.applicationInfo.loadLabel(pm).toString(), it.packageName, it.packageName !in FILES_ONLY_APPS) }
            .sortedBy { it.label.lowercase() }
    }

    val nc by NextcloudLogin.state.collectAsState()
    LaunchedEffect(nc) {
        val s = nc
        if (s is NextcloudLogin.State.Done) {
            NextcloudLogin.reset()
            nav.back()
            nav.open(s.server.start)
        }
    }
    DisposableEffect(Unit) { onDispose { if (NextcloudLogin.state.value !is NextcloudLogin.State.Waiting) NextcloudLogin.reset() } }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                title = { Text(if (editing != null) editing.label else "Connect to server") },
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.Outlined.Close, "Close") } },
                actions = {
                    if (effectiveType != ServerType.NEXTCLOUD) {
                        TextButton(onClick = { connect() }, enabled = canConnect) { Text(if (editing != null) "Save" else "Connect") }
                    }
                },
            )
        },
    ) { pad ->
        val sz = LocalSz.current
        Column(
            Modifier.fillMaxSize().padding(pad).imePadding().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) { Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
            OutlinedTextField(
                value = address, onValueChange = ::onAddress, modifier = Modifier.fillMaxWidth(),
                label = { Text("Server address") },
                placeholder = { Text("sftp://nas.local or smb://192.168.1.5/share", style = SzType.path) },
                textStyle = SzType.path.copy(fontSize = MaterialTheme.typography.bodyLarge.fontSize),
                singleLine = true, isError = error != null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                supportingText = error?.let { { Text(it) } },
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (t in ServerType.entries) {
                    val on = effectiveType == t
                    FilterChip(
                        selected = on, onClick = { chooseType(t) }, label = { Text(t.label) },
                        leadingIcon = if (on) { { Icon(Icons.Rounded.Check, null, Modifier.size(18.dp)) } } else null,
                        border = if (sz.eink) BorderStroke(if (on) 2.dp else 1.dp, Color.Black) else FilterChipDefaults.filterChipBorder(true, on),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))

            if (effectiveType == ServerType.NEXTCLOUD) {
                when (val s = nc) {
                    NextcloudLogin.State.Starting, NextcloudLogin.State.Waiting -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (!sz.eink) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); Spacer(Modifier.size(12.dp)) }
                            Text(
                                if (s == NextcloudLogin.State.Waiting) "Finish signing in in your browser, then come back here."
                                else "Opening Nextcloud…",
                                Modifier.weight(1f),
                            )
                        }
                        TextButton(onClick = { NextcloudLogin.reset() }) { Text("Cancel") }
                    }
                    else -> {
                        if (s is NextcloudLogin.State.Failed) {
                            Text(s.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            Spacer(Modifier.height(8.dp))
                        }
                        Button(
                            onClick = { NextcloudLogin.start(context, address, name.trim()) },
                            enabled = parsed != null, modifier = Modifier.fillMaxWidth(),
                        ) { Text("Sign in with Nextcloud") }
                    }
                }
            } else {
                OutlinedTextField(
                    value = user, onValueChange = { user = it; error = null }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Username") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                )
                OutlinedTextField(
                    value = password, onValueChange = { password = it; error = null }, modifier = Modifier.fillMaxWidth(),
                    label = { Text(if (keyText != null && effectiveType == ServerType.SFTP) "Key passphrase (if it has one)" else "Password") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
                if (effectiveType == ServerType.SFTP) {
                    if (keyText != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Key, null, Modifier.size(20.dp))
                            Spacer(Modifier.size(8.dp))
                            Text(keyName ?: "Key", Modifier.weight(1f))
                            TextButton(onClick = { keyText = null; keyName = null }) { Text("Use a password") }
                        }
                    } else {
                        TextButton(onClick = { keyPicker.launch(arrayOf("*/*")) }) { Text("Use a key file") }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(remember, role = Role.Switch) { remember = it },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Remember this server", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    Switch(remember, onCheckedChange = null)
                }
            }
            OutlinedTextField(
                value = name, onValueChange = { name = it }, modifier = Modifier.fillMaxWidth(),
                label = { Text("Name") }, singleLine = true,
                placeholder = { Text(parsed?.host ?: "Shown in the side panel") },
            )
            if (busy) {
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!sz.eink) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); Spacer(Modifier.size(12.dp)) }
                    Text("Connecting to ${parsed?.host ?: "the server"}…")
                }
            }

            val saved by ServerStore.servers.collectAsState()
            val others = saved.filter { it.remember && it.id != editing?.id && it.id != pendingId }
            if (editing == null && others.isNotEmpty()) {
                SectionTitle("Recent servers")
                for (s in others) {
                    ListItem(
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.clickable { nav.back(); nav.open(s.start) },
                        leadingContent = { Icon(Icons.Outlined.Dns, null) },
                        headlineContent = { Text(s.label) },
                        supportingContent = { Text(s.address, style = SzType.path, maxLines = 1, overflow = TextOverflow.MiddleEllipsis) },
                    )
                }
            }

            if (editing == null) {
                SectionTitle("Apps on this $deviceNoun")
                for (app in cloudApps) {
                    ListItem(
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.clickable {
                            if (app.foldersOk) treePicker.launch(null) else filePicker.launch(arrayOf("*/*"))
                        },
                        leadingContent = { Icon(Icons.Outlined.Cloud, null) },
                        headlineContent = { Text(app.label) },
                        supportingContent = {
                            Text(
                                if (app.foldersOk) "Choose a folder to add"
                                else "Choose files to add. ${app.label} doesn't let other apps open its folders.",
                            )
                        },
                    )
                }
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable { treePicker.launch(null) },
                    leadingContent = { Icon(Icons.Outlined.CreateNewFolder, null) },
                    headlineContent = { Text("A folder from another app") },
                    supportingContent = { Text("Dropbox, OneDrive, Box, Nextcloud and other apps that share folders") },
                )
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable { filePicker.launch(arrayOf("*/*")) },
                    leadingContent = { Icon(Icons.Outlined.NoteAdd, null) },
                    headlineContent = { Text("Files from another app") },
                    supportingContent = { Text("For apps like Google Drive that only share single files") },
                )
            }
            Spacer(Modifier.height(24.dp))
        } }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 24.dp, bottom = 4.dp),
    )
}

/** What went wrong, in the person's terms; null when they cancelled the trust question themselves. */
private fun message(e: VfsException, s: Server): String? {
    val refused = generateSequence(e as Throwable) { it.cause }.filterIsInstance<TrustRefused>().firstOrNull()
    return when {
        refused != null && refused.changed -> "${s.host}'s key has changed, so SZ Files didn't connect."
        refused != null -> null
        e is VfsException.AuthRequired -> if (s.user.isEmpty()) "Type your username and password" else "Wrong username or password"
        e is VfsException.Unavailable -> "Can't reach ${s.host}"
        e is VfsException.NotFound -> "There's no folder ${if (s.type.isDav) s.path else s.start.path} on ${s.host}"
        e is VfsException.AccessDenied -> "${s.host} doesn't let this user open that folder"
        else -> "Couldn't connect to ${s.host}"
    }
}

internal fun Uri.isTree() = DocumentsContract.isTreeUri(this)
