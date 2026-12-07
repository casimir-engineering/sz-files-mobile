package com.intuition.szfiles.core.vfs

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap

/**
 * The registry of [VfsProvider]s and of the [Location]s people can go to. One instance lives in
 * [com.intuition.szfiles.core.AppGraph.vfs]; features register their providers from `Feature.onStart`.
 */
class Vfs {
    private val providers = ConcurrentHashMap<String, VfsProvider>()
    private val locationsBySource = MutableStateFlow<Map<String, List<Location>>>(emptyMap())

    /** Primary shared storage (`/storage/emulated/0`), set at start-up; `~` in typed paths means this. */
    @Volatile
    var home: VPath = VPath.file("/storage/emulated/0")

    /** Registers [provider] for all its schemes. A later registration for the same scheme replaces the earlier one. */
    fun register(provider: VfsProvider) {
        for (s in provider.schemes) providers[s] = provider
    }

    fun providerOrNull(path: VPath): VfsProvider? = providers[path.scheme]

    /** The provider for [path]; throws [VfsException.NotSupported] if no feature serves its scheme. */
    fun provider(path: VPath): VfsProvider =
        providers[path.scheme] ?: throw VfsException.NotSupported(path, "scheme ${path.scheme}")

    /** Schemes with a registered provider. */
    val schemes: Set<String> get() = providers.keys.toSet()

    /**
     * Turns text a person typed (search bar, path bar, MCP request) into a path, or null if it does not look like
     * one. Accepts URIs (`sftp://host/dir`), absolute paths (`/sdcard/DCIM`), `~` and `~/Download`, and relative
     * paths containing a slash (`Download/WeiXin`, taken from [home]). A single word returns null: the caller
     * decides whether it is a folder under [home] or a search. Existence is not checked.
     */
    fun parseUserInput(text: String): VPath? {
        val t = text.trim()
        if (t.isEmpty()) return null
        if (t == "~") return home
        if (t.startsWith("~/")) return home.resolve(t.substring(2))
        if (t.contains("://") || t.startsWith("/")) return VPath.parse(t)
        if ('/' in t && !t.startsWith(".")) return home.resolve(t)
        return null
    }

    // ---- Locations -------------------------------------------------------------------------------------------

    /** Every known place (volumes, servers, friends' shares...), in publishing order. */
    val locations: StateFlow<List<Location>> get() = _locations.asStateFlow()
    private val _locations = MutableStateFlow<List<Location>>(emptyList())

    /**
     * Replaces the locations published by [source] (a feature id, e.g. "local", "remote", "friends").
     * Call again whenever they change (USB drive plugged in, server added).
     */
    fun publishLocations(source: String, list: List<Location>) {
        locationsBySource.update { it + (source to list) }
        _locations.value = locationsBySource.value.values.flatten()
    }

    /** The location whose root contains [path] most closely, if any. */
    fun locationOf(path: VPath): Location? =
        _locations.value.filter { it.root.contains(path) }.maxByOrNull { it.root.path.length }
}
