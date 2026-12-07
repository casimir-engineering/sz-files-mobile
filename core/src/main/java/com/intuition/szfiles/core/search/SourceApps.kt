package com.intuition.szfiles.core.search

/**
 * The apps files came from that the index knows (package, label), most files first, for the search App chip.
 * Set by the index feature. Called off the main thread.
 */
object SourceApps {
    @Volatile
    var known: (() -> List<Pair<String, String>>)? = null
}
