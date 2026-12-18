package com.mihwar.browser

import android.util.Log
import android.webkit.WebSettings
import java.net.URI

data class BlobValidationResult(
    val allowed: Boolean,
    val sanitizedFileName: String = "",
    val normalizedMime: String = "",
    val rejectReason: String = ""
)

/**
 * Core security policy verifier for Mihwar Browser:
 * - Cleartext & mixed-content policy enforcement
 * - Strict JS Bridge origin matching (never trusts WebView.title)
 * - Blob download size, MIME, extension, and filename sanitization
 * - Privacy-safe local security logging (never logs query strings, cookies, or secret URLs)
 */
object SecurityGuard {
    private const val TAG = "MihwarSecurity"
    const val MAX_BLOB_DECODED_BYTES = 15 * 1024 * 1024 // 15 MB hard cap
    const val MAX_BLOB_BASE64_CHARS = 21 * 1024 * 1024  // ~15 MB decoded in Base64
    const val MAX_MEDIA_ITEMS_PER_CALL = 20

    private val DEV_CLEARTEXT_HOSTS = setOf("localhost", "127.0.0.1", "10.0.2.2")

    private val BLOCKED_EXTENSIONS = setOf(
        "apk", "apks", "xapk", "dex", "so", "sh", "bat", "cmd",
        "exe", "msi", "dll", "jar", "js", "vbs", "ps1", "scr"
    )

    private val ALLOWED_MIME_PREFIXES = listOf(
        "image/", "video/", "audio/", "text/plain", "text/csv",
        "application/pdf", "application/zip", "application/json",
        "application/vnd.openxmlformats-officedocument",
        "application/msword", "application/vnd.ms-excel",
        "application/octet-stream"
    )

    /**
     * Checks whether cleartext HTTP is permitted for the given URL under our strict policy.
     * Production: ALWAYS false for http://.
     * Debug: ONLY localhost, 127.0.0.1, or 10.0.2.2.
     */
    fun isCleartextAllowed(url: String?, isDebugBuild: Boolean): Boolean {
        if (url.isNullOrBlank()) return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme == "https") return true
        if (scheme != "http") return false
        if (!isDebugBuild) return false
        val host = uri.host?.lowercase().orEmpty()
        return DEV_CLEARTEXT_HOSTS.contains(host)
    }

    /**
     * Mixed content is NEVER allowed by default; requires explicit per-site opt-in.
     */
    fun resolveMixedContentMode(allowMixedForSite: Boolean): Int {
        return if (allowMixedForSite) {
            WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        } else {
            WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
    }

    /**
     * Third-party cookies are disabled by default and ALWAYS disabled in Secret Mode.
     */
    fun resolveThirdPartyCookies(allowThirdPartyForSite: Boolean, isSecretTab: Boolean): Boolean {
        if (isSecretTab) return false
        return allowThirdPartyForSite
    }

    /**
     * Secret tabs must NEVER persist history entries.
     */
    fun shouldRecordHistory(isSecretTab: Boolean, url: String?): Boolean {
        if (isSecretTab) return false
        if (url.isNullOrBlank()) return false
        val low = url.lowercase()
        return low.startsWith("http://") || low.startsWith("https://")
    }

    /**
     * Extracts canonical origin "scheme://host[:port]" from an http/https URL.
     * Returns empty string for non-http/https schemes (file:, data:, javascript:, about:).
     */
    fun canonicalOrigin(url: String?): String {
        if (url.isNullOrBlank()) return ""
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return ""
        val scheme = uri.scheme?.lowercase() ?: return ""
        if (scheme != "http" && scheme != "https") return ""
        val host = uri.host?.lowercase() ?: return ""
        val defaultPort = if (scheme == "https") 443 else 80
        val port = if (uri.port == -1 || uri.port == defaultPort) -1 else uri.port
        return if (port == -1) "$scheme://$host" else "$scheme://$host:$port"
    }

    /**
     * Security check for @JavascriptInterface calls:
     * Compares caller-reported origin against the WebView tab's actual navigated URL.
     */
    fun isOriginMatching(callerOrigin: String?, tabCurrentUrl: String?): Boolean {
        val expected = canonicalOrigin(tabCurrentUrl)
        val actual = canonicalOrigin(callerOrigin)
        if (expected.isEmpty() || actual.isEmpty()) return false
        return expected == actual
    }

    /**
     * Validates a Base64 blob download payload from JS Bridge against size, MIME, and extension rules.
     */
    fun validateBlobDownload(
        callerOrigin: String?,
        tabCurrentUrl: String?,
        dataUrl: String?,
        mimeType: String?,
        fileName: String?
    ): BlobValidationResult {
        if (!isOriginMatching(callerOrigin, tabCurrentUrl)) {
            return BlobValidationResult(false, rejectReason = "origin_mismatch")
        }
        if (dataUrl.isNullOrBlank() || !dataUrl.contains("base64,")) {
            return BlobValidationResult(false, rejectReason = "invalid_data_url")
        }
        val base64Part = dataUrl.substringAfter("base64,", "")
        if (base64Part.isEmpty() || base64Part.length > MAX_BLOB_BASE64_CHARS) {
            return BlobValidationResult(false, rejectReason = "payload_too_large")
        }
        val estimatedBytes = (base64Part.length.toLong() * 3L) / 4L
        if (estimatedBytes > MAX_BLOB_DECODED_BYTES) {
            return BlobValidationResult(false, rejectReason = "decoded_size_exceeded")
        }

        val normMime = (mimeType ?: "").substringBefore(";").trim().lowercase()
            .ifBlank { "application/octet-stream" }
        val mimeOk = ALLOWED_MIME_PREFIXES.any { pref ->
            if (pref.endsWith("/")) normMime.startsWith(pref) else normMime == pref || normMime.startsWith(pref)
        }
        if (!mimeOk) {
            return BlobValidationResult(false, rejectReason = "disallowed_mime")
        }

        val cleanName = sanitizeFileName(fileName)
        val ext = cleanName.substringAfterLast(".", "").lowercase()
        if (ext.isNotEmpty() && BLOCKED_EXTENSIONS.contains(ext)) {
            return BlobValidationResult(false, rejectReason = "blocked_extension")
        }

        return BlobValidationResult(true, sanitizedFileName = cleanName, normalizedMime = normMime)
    }

    fun sanitizeFileName(raw: String?): String {
        val base = (raw ?: "").substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^a-zA-Z0-9._\\-\\u0600-\\u06FF ]"), "_")
            .trim('.')
            .trim()
        return if (base.isBlank()) "mihwar_file_${System.currentTimeMillis()}" else base.take(120)
    }

    /**
     * Local security audit logger — strictly redacts query parameters, paths, and secret tab hosts.
     */
    fun logSecurityEvent(event: String, host: String?, isSecret: Boolean) {
        val safeHost = if (isSecret) "[secret-tab]" else (host?.lowercase()?.take(64) ?: "unknown")
        runCatching { Log.w(TAG, "event=$event host=$safeHost") }
    }
}
