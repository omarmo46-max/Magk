package com.magk.app.sandbox.engine

/** Tiny persistence seam (SharedPreferences in the app, a map in tests). */
interface KeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String?)

    /**
     * Like [putString] but guaranteed to be on disk when it returns. Used for state that must survive the
     * app being killed right afterwards (a requested rollback, a rollback result). Defaults to [putString]
     * for stores that are synchronous anyway.
     */
    fun putStringDurable(key: String, value: String?) = putString(key, value)
}

class MemoryStore : KeyValueStore {
    private val m = HashMap<String, String>()
    override fun getString(key: String) = m[key]
    override fun putString(key: String, value: String?) { if (value == null) m.remove(key) else m[key] = value }
}

/** User-facing engine preferences. */
class EngineSettings(private val store: KeyValueStore) {
    var engine: SandboxEngine
        get() = SandboxEngine.fromId(store.getString(K_ENGINE)) ?: SandboxEngine.DEFAULT
        set(v) = store.putString(K_ENGINE, v.id)

    /** When true (default) a failing gVisor never blocks shells: PRoot takes over. */
    var allowFallback: Boolean
        get() = store.getString(K_FALLBACK) != "0"
        set(v) = store.putString(K_FALLBACK, if (v) "1" else "0")

    var platform: GVisorPlatform
        get() = GVisorPlatform.fromId(store.getString(K_PLATFORM)) ?: GVisorPlatform.DEFAULT
        set(v) = store.putString(K_PLATFORM, v.id)

    var networkMode: NetworkMode
        get() = NetworkMode.fromId(store.getString(K_NET)) ?: NetworkMode.DEFAULT
        set(v) = store.putString(K_NET, v.id)

    /** gVisor native overlay (write layer backed by a file; instant discard). */
    var nativeOverlay: Boolean
        get() = store.getString(K_OVERLAY) == "1"
        set(v) = store.putString(K_OVERLAY, if (v) "1" else "0")

    // ---- probe cache -------------------------------------------------------

    internal fun cachedStatus(key: String): GVisorStatus? {
        val raw = store.getString(K_PROBE) ?: return null
        val parts = raw.split('\u001f')
        if (parts.size < 5 || parts[0] != key) return null
        val state = runCatching { GVisorState.valueOf(parts[1]) }.getOrNull() ?: return null
        return GVisorStatus(state, parts[4], parts[3].ifEmpty { null }, GVisorPlatform.fromId(parts[2]))
    }

    internal fun cacheStatus(key: String, s: GVisorStatus) {
        store.putString(K_PROBE, listOf(key, s.state.name, s.workingPlatform?.id ?: "", s.version ?: "", s.detail.replace('\u001f', ' ')).joinToString("\u001f"))
    }

    internal fun clearProbeCache() = store.putString(K_PROBE, null)

    private companion object {
        const val K_ENGINE = "engine"
        const val K_FALLBACK = "engine_fallback"
        const val K_PLATFORM = "gvisor_platform"
        const val K_NET = "network_mode"
        const val K_OVERLAY = "gvisor_overlay"
        const val K_PROBE = "gvisor_probe"
    }
}
