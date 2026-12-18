package com.mihwar.browser

import android.app.DownloadManager
import java.net.URI
import java.net.URLDecoder
import java.util.Locale

enum class DownloadStatus(val labelAr: String) {
    RUNNING("جارٍ"),
    PAUSED("متوقف"),
    COMPLETED("مكتمل"),
    FAILED("فشل"),
    CANCELED("ملغي");

    companion object {
        fun fromName(raw: String?): DownloadStatus =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: COMPLETED
    }
}

enum class DownloadListUiState {
    LOADING,
    EMPTY,
    CONTENT,
    ERROR
}

data class ResolvedDownloadMeta(
    val fileName: String,
    val mimeType: String,
    val extension: String,
    val sourceHost: String,
    val isDangerous: Boolean
)

/**
 * Pure-Kotlin download analyzer & policy engine (100% JVM-testable):
 * - Content-Disposition + URL filename/MIME/extension resolution
 * - Automatic duplicate filename numbering: report.pdf -> report (1).pdf
 * - Dangerous executable/APK detection
 * - DownloadManager status & progress mapping
 * - Download Center UI state resolution (LOADING / EMPTY / CONTENT / ERROR)
 */
object DownloadHelper {
    private val DANGEROUS_EXTENSIONS = setOf(
        "apk", "apks", "xapk", "dex", "so", "sh", "bat", "cmd",
        "exe", "msi", "dll", "jar", "vbs", "ps1", "scr"
    )

    private val EXTENSION_TO_MIME = mapOf(
        "pdf" to "application/pdf",
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "png" to "image/png",
        "webp" to "image/webp",
        "gif" to "image/gif",
        "mp4" to "video/mp4",
        "webm" to "video/webm",
        "mp3" to "audio/mpeg",
        "m4a" to "audio/mp4",
        "wav" to "audio/wav",
        "zip" to "application/zip",
        "rar" to "application/vnd.rar",
        "txt" to "text/plain",
        "csv" to "text/csv",
        "json" to "application/json",
        "doc" to "application/msword",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xls" to "application/vnd.ms-excel",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "apk" to "application/vnd.android.package-archive",
        "m3u8" to "application/vnd.apple.mpegurl",
        "mpd" to "application/dash+xml"
    )

    private val MIME_TO_EXTENSION = mapOf(
        "application/pdf" to "pdf",
        "image/jpeg" to "jpg",
        "image/png" to "png",
        "image/webp" to "webp",
        "image/gif" to "gif",
        "video/mp4" to "mp4",
        "video/webm" to "webm",
        "audio/mpeg" to "mp3",
        "audio/mp4" to "m4a",
        "application/zip" to "zip",
        "text/plain" to "txt",
        "text/csv" to "csv",
        "application/json" to "json",
        "application/vnd.android.package-archive" to "apk"
    )

    fun extractFileNameFromDisposition(contentDisposition: String?): String? {
        if (contentDisposition.isNullOrBlank()) return null
        val utf8Regex = Regex("filename\\*\\s*=\\s*(?:UTF-8''|utf-8'')([^;\\r\\n]+)")
        utf8Regex.find(contentDisposition)?.groupValues?.getOrNull(1)?.let { encoded ->
            val decoded = runCatching { URLDecoder.decode(encoded.trim().trim('"'), "UTF-8") }.getOrNull()
            if (!decoded.isNullOrBlank()) return decoded
        }
        val plainRegex = Regex("filename\\s*=\\s*\"?([^\";\\r\\n]+)\"?")
        return plainRegex.find(contentDisposition)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
    }

    fun resolveMeta(
        url: String,
        contentDisposition: String?,
        providedMime: String?,
        refererUrl: String = ""
    ): ResolvedDownloadMeta {
        val host = UrlResolver.extractHost(refererUrl).ifBlank { UrlResolver.extractHost(url) }
        val dispName = extractFileNameFromDisposition(contentDisposition)
        val urlPathName = runCatching {
            val path = URI(url).path.orEmpty()
            val seg = path.substringAfterLast('/').trim()
            if (seg.isNotBlank()) URLDecoder.decode(seg, "UTF-8") else ""
        }.getOrDefault("")

        var rawName = (dispName ?: urlPathName).trim()
        val normProvidedMime = providedMime?.substringBefore(";")?.trim()?.lowercase().orEmpty()
        var ext = rawName.substringAfterLast('.', "").lowercase().takeIf { rawName.contains('.') } ?: ""

        if (ext.isBlank() && normProvidedMime.isNotBlank()) {
            ext = MIME_TO_EXTENSION[normProvidedMime].orEmpty()
        }
        if (rawName.isBlank()) {
            rawName = if (ext.isNotBlank()) "mihwar_download.$ext" else "mihwar_download.bin"
        } else if (!rawName.contains('.') && ext.isNotBlank()) {
            rawName = "$rawName.$ext"
        }

        val sanitized = SecurityGuard.sanitizeFileName(rawName)
        val finalExt = sanitized.substringAfterLast('.', "").lowercase().takeIf { sanitized.contains('.') } ?: ""
        val resolvedMime = when {
            normProvidedMime.isNotBlank() && normProvidedMime != "application/octet-stream" -> normProvidedMime
            finalExt.isNotBlank() && EXTENSION_TO_MIME.containsKey(finalExt) -> EXTENSION_TO_MIME[finalExt]!!
            normProvidedMime.isNotBlank() -> normProvidedMime
            else -> "application/octet-stream"
        }

        return ResolvedDownloadMeta(
            fileName = sanitized,
            mimeType = resolvedMime,
            extension = finalExt,
            sourceHost = host,
            isDangerous = isDangerousExtension(sanitized)
        )
    }

    fun isDangerousExtension(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase().takeIf { fileName.contains('.') } ?: return false
        return DANGEROUS_EXTENSIONS.contains(ext)
    }

    /**
     * Automatically deduplicates file names: "report.pdf" -> "report (1).pdf" -> "report (2).pdf".
     */
    fun resolveUniqueFileName(desiredName: String, existingNames: Collection<String>): String {
        val clean = SecurityGuard.sanitizeFileName(desiredName)
        val existingLower = existingNames.map { it.lowercase(Locale.ROOT) }.toHashSet()
        if (!existingLower.contains(clean.lowercase(Locale.ROOT))) return clean

        val dotIdx = clean.lastIndexOf('.')
        val base = if (dotIdx > 0) clean.substring(0, dotIdx) else clean
        val ext = if (dotIdx > 0) clean.substring(dotIdx) else ""
        var counter = 1
        while (counter <= 999) {
            val candidate = "$base ($counter)$ext"
            if (!existingLower.contains(candidate.lowercase(Locale.ROOT))) return candidate
            counter++
        }
        return "${base}_${System.currentTimeMillis()}$ext"
    }

    fun computeProgressPercent(downloadedBytes: Long, totalBytes: Long): Int {
        if (totalBytes <= 0L) return -1
        return ((downloadedBytes.coerceAtLeast(0L) * 100L) / totalBytes).toInt().coerceIn(0, 100)
    }

    fun formatByteSize(bytes: Long): String {
        if (bytes <= 0L) return "غير معروف"
        return when {
            bytes < 1024L -> "$bytes B"
            bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
            bytes < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
            else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        }
    }

    fun mapDownloadManagerStatus(dmStatus: Int): DownloadStatus = when (dmStatus) {
        DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PENDING -> DownloadStatus.RUNNING
        DownloadManager.STATUS_PAUSED -> DownloadStatus.PAUSED
        DownloadManager.STATUS_SUCCESSFUL -> DownloadStatus.COMPLETED
        DownloadManager.STATUS_FAILED -> DownloadStatus.FAILED
        else -> DownloadStatus.RUNNING
    }

    fun resolveUiState(isLoading: Boolean, itemCount: Int, hasError: Boolean): DownloadListUiState = when {
        isLoading && itemCount == 0 -> DownloadListUiState.LOADING
        hasError && itemCount == 0 -> DownloadListUiState.ERROR
        itemCount == 0 -> DownloadListUiState.EMPTY
        else -> DownloadListUiState.CONTENT
    }
}
