package com.mihwar.browser

import org.json.JSONObject

enum class SitePermissionType {
    CAMERA,
    MICROPHONE,
    GEOLOCATION
}

enum class PermissionDecision {
    ALLOW,
    DENY
}

data class SiteDisplayPrefs(
    val desktopMode: Boolean? = null,
    val darkWeb: Boolean? = null,
    val textZoom: Int? = null,
    val allowMixedContent: Boolean = false,
    val allowThirdPartyCookies: Boolean = false
)

/**
 * Per-origin permissions, display preferences, mixed-content exception,
 * and third-party cookie exception persisted locally in MihwarMemoryStore.
 */
class SitePermissionsManager(private val store: MihwarMemoryStore) {

    private val cache = mutableMapOf<String, MutableMap<String, String>>()
    private val displayPrefs = mutableMapOf<String, SiteDisplayPrefs>()

    init {
        load()
    }

    private fun load() {
        cache.clear()
        val raw = store.load("site_permissions_v9", "")
        if (raw.isNotBlank()) {
            try {
                val root = JSONObject(raw)
                val keys = root.keys()
                while (keys.hasNext()) {
                    val origin = keys.next()
                    val obj = root.optJSONObject(origin) ?: continue
                    val map = mutableMapOf<String, String>()
                    val pKeys = obj.keys()
                    while (pKeys.hasNext()) {
                        val pk = pKeys.next()
                        map[pk] = obj.optString(pk)
                    }
                    cache[origin] = map
                }
            } catch (_: Exception) {}
        }

        displayPrefs.clear()
        val rawDisp = store.load("site_display_prefs_v9", "")
        if (rawDisp.isNotBlank()) {
            try {
                val root = JSONObject(rawDisp)
                val keys = root.keys()
                while (keys.hasNext()) {
                    val host = keys.next()
                    val obj = root.optJSONObject(host) ?: continue
                    displayPrefs[host] = SiteDisplayPrefs(
                        desktopMode = if (obj.has("d")) obj.optBoolean("d") else null,
                        darkWeb = if (obj.has("dk")) obj.optBoolean("dk") else null,
                        textZoom = if (obj.has("z")) obj.optInt("z") else null,
                        allowMixedContent = obj.optBoolean("mc", false),
                        allowThirdPartyCookies = obj.optBoolean("tpc", false)
                    )
                }
            } catch (_: Exception) {}
        }
    }

    private fun save() {
        val root = JSONObject()
        for ((origin, map) in cache) {
            if (map.isEmpty()) continue
            val obj = JSONObject()
            for ((k, v) in map) obj.put(k, v)
            root.put(origin, obj)
        }
        store.save("site_permissions_v9", root.toString())
    }

    private fun saveDisplayPrefs() {
        val root = JSONObject()
        for ((host, pref) in displayPrefs) {
            val obj = JSONObject()
            pref.desktopMode?.let { obj.put("d", it) }
            pref.darkWeb?.let { obj.put("dk", it) }
            pref.textZoom?.let { obj.put("z", it) }
            if (pref.allowMixedContent) obj.put("mc", true)
            if (pref.allowThirdPartyCookies) obj.put("tpc", true)
            if (obj.length() > 0) root.put(host, obj)
        }
        store.save("site_display_prefs_v9", root.toString())
    }

    fun getDecision(origin: String, type: SitePermissionType): PermissionDecision? {
        val norm = origin.lowercase().trim()
        val v = cache[norm]?.get(type.name) ?: return null
        return runCatching { PermissionDecision.valueOf(v) }.getOrNull()
    }

    fun setDecision(origin: String, type: SitePermissionType, decision: PermissionDecision) {
        val norm = origin.lowercase().trim()
        if (norm.isEmpty()) return
        val map = cache.getOrPut(norm) { mutableMapOf() }
        map[type.name] = decision.name
        save()
    }

    fun getDisplayPrefs(host: String): SiteDisplayPrefs =
        displayPrefs[host.lowercase().trim()] ?: SiteDisplayPrefs()

    fun setDesktopMode(host: String, enabled: Boolean?) {
        val norm = host.lowercase().trim()
        if (norm.isEmpty()) return
        displayPrefs[norm] = getDisplayPrefs(norm).copy(desktopMode = enabled)
        saveDisplayPrefs()
    }

    fun setDarkWeb(host: String, enabled: Boolean?) {
        val norm = host.lowercase().trim()
        if (norm.isEmpty()) return
        displayPrefs[norm] = getDisplayPrefs(norm).copy(darkWeb = enabled)
        saveDisplayPrefs()
    }

    fun setTextZoom(host: String, zoom: Int?) {
        val norm = host.lowercase().trim()
        if (norm.isEmpty()) return
        displayPrefs[norm] = getDisplayPrefs(norm).copy(textZoom = zoom)
        saveDisplayPrefs()
    }

    fun setAllowMixedContent(host: String, allow: Boolean) {
        val norm = host.lowercase().trim()
        if (norm.isEmpty()) return
        displayPrefs[norm] = getDisplayPrefs(norm).copy(allowMixedContent = allow)
        saveDisplayPrefs()
    }

    fun setAllowThirdPartyCookies(host: String, allow: Boolean) {
        val norm = host.lowercase().trim()
        if (norm.isEmpty()) return
        displayPrefs[norm] = getDisplayPrefs(norm).copy(allowThirdPartyCookies = allow)
        saveDisplayPrefs()
    }

    fun clearOrigin(origin: String) {
        val norm = origin.lowercase().trim()
        cache.remove(norm)
        displayPrefs.remove(norm)
        save()
        saveDisplayPrefs()
    }

    fun clearAll() {
        cache.clear()
        displayPrefs.clear()
        save()
        saveDisplayPrefs()
    }

    fun listSavedRules(): List<Pair<String, Map<String, String>>> =
        cache.entries.map { it.key to it.value.toMap() }.sortedBy { it.first }
}
