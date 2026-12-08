package com.intuition.szfiles.friends

import com.intuition.szfiles.core.ui.*

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import com.intuition.szfiles.core.feature.LocalNavigator
import org.json.JSONArray
import org.json.JSONObject

/**
 * The page that shows Shenzhen 3D's Friends panel (assets/friends-panel, built by tools/update-friends.sh): one
 * WebView per mode, kept for the activity's life so the panel stays where the person left it.
 */
internal class PanelPage private constructor(context: Context, val mode: String) {
    @SuppressLint("SetJavaScriptEnabled")
    val web = WebView(context)
    val bridge = PanelBridge(web, "panel-$mode-${System.identityHashCode(web)}")
    private var loaded = false
    private val queue = ArrayList<String>()

    init {
        web.setBackgroundColor(Color.TRANSPARENT)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = true
        web.addJavascriptInterface(bridge, "SZFriendsAndroid")
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            override fun onPageFinished(view: WebView, url: String) {
                loaded = true
                theme(dark)
                queue.forEach { web.evaluateJavascript(it, null) }
                queue.clear()
            }
        }
        web.loadUrl("file:///android_asset/friends-panel/index.html" + if (mode == SETTINGS) "#settings" else "")
    }

    fun js(script: String) {
        if (loaded) web.evaluateJavascript(script, null) else queue += script
    }

    /** The app's theme (Settings › Theme), which may differ from the system's. */
    var dark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        private set

    fun theme(dark: Boolean) {
        this.dark = dark
        js("window.szfHost&&window.szfHost.theme($dark)")
    }

    fun open(conversationId: String?) =
        js("window.szfHost&&window.szfHost.open(${conversationId?.let { JSONObject.quote(it) } ?: "null"})")

    /** Holds files for the friend chosen next ("Send 2 files to…"). */
    fun send(files: JSONArray) = js("window.szfHost&&window.szfHost.send($files)")

    /** Files shared from another app may be waiting: the page looks again. */
    fun lookForShares() = js("document.dispatchEvent(new Event('visibilitychange'))")

    companion object {
        const val PANEL = "panel"
        const val SETTINGS = "settings"
        private val pages = HashMap<Pair<Int, String>, PanelPage>()

        fun get(activity: Activity, mode: String): PanelPage =
            pages.getOrPut(System.identityHashCode(activity) to mode) { PanelPage(activity, mode) }

        /** The panel page of [activity] if it was made already. */
        fun existing(activity: Activity, mode: String = PANEL): PanelPage? = pages[System.identityHashCode(activity) to mode]

        fun destroy(activity: Activity) {
            val key = System.identityHashCode(activity)
            for (k in pages.keys.filter { it.first == key }) {
                pages.remove(k)?.let { FriendsHost.forget(it.bridge.label); it.web.destroy() }
            }
        }
    }
}

@Composable
internal fun FriendsPageView(mode: String, arg: String = "") {
    val activity = LocalContext.current as Activity
    val nav = LocalNavigator.current
    val page = PanelPage.get(activity, mode)
    val dark = LocalSz.current.dark
    DisposableEffect(nav) {
        FriendsHost.navigator = nav
        onDispose { if (FriendsHost.navigator === nav) FriendsHost.navigator = null }
    }
    // Settings: which app on this phone holds Friends for every app (null: this one keeps it to itself).
    var homeName by remember { mutableStateOf<String?>(null) }
    if (mode == PanelPage.SETTINGS) LaunchedEffect(Unit) {
        homeName = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { app.shenzhen.friends.embed.SZFriends.homeName() }.getOrNull()
        }
    }
    LaunchedEffect(page, dark) { page.theme(dark) }
    LaunchedEffect(page, arg) {
        when {
            arg == "shared" -> page.lookForShares()
            arg.startsWith("open:") -> page.open(arg.removePrefix("open:").ifEmpty { null })
        }
    }
    DisposableEffect(page) {
        page.web.onResume()
        onDispose { (page.web.parent as? ViewGroup)?.removeView(page.web) }
    }
    if (mode == PanelPage.PANEL) {
        BackHandler {
            page.web.evaluateJavascript("window.szfHost?window.szfHost.back():'close'") { result ->
                if (result?.trim('"') != "pop") nav.back()
            }
        }
    }
    Column(Modifier.fillMaxSize().background(if (dark) ComposeColor(0xFF192226) else ComposeColor(0xFFF7F9F9))
        .systemBarsPadding().imePadding()) {
        homeName?.let { name ->
            Text(
                "Friends for all your apps is in $name.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
        AndroidView(
            factory = { (page.web.parent as? ViewGroup)?.removeView(page.web); page.web },
            modifier = Modifier.fillMaxSize(),
        )
    }
}
