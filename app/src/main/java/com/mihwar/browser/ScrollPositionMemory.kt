package com.mihwar.browser

data class FloatingOverlayState(
    val lastUrl: String,
    val bubbleX: Int,
    val bubbleY: Int
)

/**
 * Remembers per-URL reading scroll positions (normal tabs only) and
 * Floating Mini-Browser state (last URL & bubble coordinates).
 */
class ScrollPositionMemory(
    private val store: KeyValueStore,
    private val maxEntries: Int = 60
) {
    companion object {
        private const val KEY_SCROLL_MAP = "mihwar_scroll_memory_v1"
        private const val KEY_FLOAT_URL = "mihwar_float_last_url"
        private const val KEY_FLOAT_X = "mihwar_float_bubble_x"
        private const val KEY_FLOAT_Y = "mihwar_float_bubble_y"
    }

    private val cache = LinkedHashMap<String, Int>(maxEntries, 0.75f, true)
    private var loaded = false

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val raw = store.load(KEY_SCROLL_MAP, "")
        if (raw.isBlank()) return
        for (line in raw.split("\n")) {
            val sep = line.lastIndexOf('|')
            if (sep <= 0) continue
            val url = line.substring(0, sep)
            val y = line.substring(sep + 1).toIntOrNull() ?: continue
            if (y >= 0) cache[url] = y
        }
    }

    fun recordScroll(url: String, scrollY: Int, isSecret: Boolean) {
        if (isSecret || !url.startsWith("http") || scrollY < 0) return
        ensureLoaded()
        cache[url] = scrollY
        while (cache.size > maxEntries) {
            val oldestKey = cache.keys.firstOrNull() ?: break
            cache.remove(oldestKey)
        }
        persistCache()
    }

    fun getSavedScroll(url: String, isSecret: Boolean): Int {
        if (isSecret || !url.startsWith("http")) return 0
        ensureLoaded()
        return cache[url] ?: 0
    }

    private fun persistCache() {
        val encoded = cache.entries.joinToString("\n") { "${it.key}|${it.value}" }
        store.save(KEY_SCROLL_MAP, encoded)
    }

    fun saveFloatingState(url: String, bubbleX: Int, bubbleY: Int) {
        if (url.startsWith("http")) store.save(KEY_FLOAT_URL, url)
        store.saveInt(KEY_FLOAT_X, bubbleX)
        store.saveInt(KEY_FLOAT_Y, bubbleY)
    }

    fun loadFloatingState(): FloatingOverlayState = FloatingOverlayState(
        lastUrl = store.load(KEY_FLOAT_URL, "https://www.google.com"),
        bubbleX = store.loadInt(KEY_FLOAT_X, 24),
        bubbleY = store.loadInt(KEY_FLOAT_Y, 260)
    )
}
