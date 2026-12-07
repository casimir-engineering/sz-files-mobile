package com.intuition.szfiles.friends

import com.intuition.szfiles.core.AppGraph
import org.json.JSONObject
import java.io.File

/**
 * Where Friends published each file it received (the `received` view), appended to the app's
 * `friends-received.txt`, one absolute path per line. The index reads it (`:index` FriendsReceived.kt): only these
 * files show as coming from Shenzhen Friends.
 */
internal object ReceivedLog {
    private const val FILE = "friends-received.txt"
    private val lock = Any()
    private var known: MutableSet<String>? = null

    fun take(data: JSONObject?) {
        val files = data?.optJSONArray("files") ?: return
        val paths = (0 until files.length()).mapNotNull { i ->
            files.optJSONObject(i)?.optString("path")?.takeIf { it.startsWith("/") }
        }
        if (paths.isEmpty()) return
        synchronized(lock) {
            val file = File(AppGraph.context.filesDir, FILE)
            val set = known ?: runCatching { file.readLines().toHashSet() }.getOrDefault(HashSet()).also { known = it }
            val added = paths.filter { set.add(it) }
            if (added.isEmpty()) return
            // Written whole and renamed, so the index never reads half a line.
            val tmp = File(file.path + ".tmp")
            tmp.writeText(set.joinToString("\n", postfix = "\n"))
            tmp.renameTo(file)
        }
    }
}
