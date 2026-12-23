package com.mihwar.browser

import java.net.URI
import java.net.URLEncoder

enum class SearchEngine(val id: String, val label: String, val template: String) {
    GOOGLE("google", "Google", "https://www.google.com/search?q=%s"),
    DUCKDUCKGO("ddg", "DuckDuckGo", "https://duckduckgo.com/?q=%s"),
    BRAVE("brave", "Brave Search", "https://search.brave.com/search?q=%s"),
    STARTPAGE("startpage", "Startpage", "https://www.startpage.com/sp/search?query=%s"),
    BING("bing", "Bing", "https://www.bing.com/search?q=%s");

    companion object {
        fun fromId(id: String): SearchEngine =
            entries.firstOrNull { it.id == id } ?: GOOGLE
    }
}

object UrlResolver {
    private val IPV4_REGEX = Regex("^\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?(/.*)?$")
    private val LOCALHOST_REGEX = Regex("^localhost(:\\d+)?(/.*)?$", RegexOption.IGNORE_CASE)
    private val DOMAIN_REGEX = Regex("^[a-zA-Z0-9-]+(\\.[a-zA-Z0-9-]+)+(:\\d+)?(/.*)?$")
    private val COMMON_FILE_EXTS = setOf(
        "txt", "pdf", "doc", "docx", "xls", "xlsx", "png", "jpg", "jpeg",
        "gif", "mp4", "mp3", "apk", "zip", "json", "xml", "csv", "md"
    )

    fun extractHost(url: String?): String {
        if (url.isNullOrBlank()) return ""
        return try {
            val normalized = if (url.contains("://")) url else "https://$url"
            URI(normalized).host?.lowercase().orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    fun resolveInput(raw: String, engine: SearchEngine = SearchEngine.GOOGLE): String {
        val q = raw.trim()
        if (q.isEmpty()) return ""
        val lower = q.lowercase()
        if (lower.startsWith("http://") || lower.startsWith("https://")) return q
        if (LOCALHOST_REGEX.matches(q) || IPV4_REGEX.matches(q)) return "http://$q"
        if (!q.contains(" ") && DOMAIN_REGEX.matches(q)) {
            val hostPart = q.substringBefore("/").substringBefore(":")
            val lastLabel = hostPart.substringAfterLast(".").lowercase()
            val hasLetter = hostPart.any { it.isLetter() }
            if (hasLetter && lastLabel.length >= 2 && lastLabel.all { it.isLetter() } && !COMMON_FILE_EXTS.contains(lastLabel)) {
                return "https://$q"
            }
        }
        val encoded = URLEncoder.encode(q, "UTF-8")
        return engine.template.replace("%s", encoded)
    }

    private val trackingParamPrefixes = listOf("utm_", "ga_", "hsa_")
    private val trackingParamExact = hashSetOf(
        "fbclid", "gclid", "dclid", "yclid", "msclkid", "mc_cid", "mc_eid",
        "si", "igsh", "igshid", "ref_src", "ref_url", "spm", "feature"
    )

    /**
     * Strips common ad/social tracking parameters from a URL while preserving
     * essential parameters (e.g., YouTube v=, t=, list=, q=).
     */
    fun stripTrackingParams(rawUrl: String): String {
        val qIdx = rawUrl.indexOf('?')
        if (qIdx < 0) return rawUrl
        val hashIdx = rawUrl.indexOf('#', qIdx)
        val base = rawUrl.substring(0, qIdx)
        val query = if (hashIdx >= 0) rawUrl.substring(qIdx + 1, hashIdx) else rawUrl.substring(qIdx + 1)
        val fragment = if (hashIdx >= 0) rawUrl.substring(hashIdx) else ""
        if (query.isBlank()) return base + fragment

        val kept = query.split('&').filter { pair ->
            val key = pair.substringBefore('=').lowercase()
            key.isNotEmpty() &&
                !trackingParamExact.contains(key) &&
                trackingParamPrefixes.none { key.startsWith(it) }
        }
        return if (kept.isEmpty()) base + fragment else "$base?${kept.joinToString("&")}$fragment"
    }

}
