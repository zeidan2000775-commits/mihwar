package com.mihwar.browser

import android.content.Context
import android.webkit.WebView
import java.io.File

data class OfflinePageRecord(
    val id: Long,
    val title: String,
    val url: String,
    val filePath: String,
    val savedAt: Long,
    val sizeBytes: Long = 0L
)

/**
 * Pure-Kotlin metadata store + Android WebView MHT archive saver for Offline Saved Pages.
 * Powers the "محفوظة بدون إنترنت" tab inside مكتبة مِحْوَر (100% local, zero cloud).
 */
class OfflinePagesManager(private val store: KeyValueStore, private val maxPages: Int = 50) {
    companion object {
        private const val KEY_OFFLINE_PAGES = "mihwar_offline_pages_v1"
    }

    fun listPages(): List<OfflinePageRecord> {
        val raw = store.load(KEY_OFFLINE_PAGES, "")
        if (raw.isBlank()) return emptyList()
        val out = ArrayList<OfflinePageRecord>()
        for (line in raw.split("\n")) {
            val parts = line.split("\t")
            if (parts.size < 5) continue
            val id = parts[0].toLongOrNull() ?: continue
            val title = parts[1]
            val url = parts[2]
            val path = parts[3]
            val savedAt = parts[4].toLongOrNull() ?: id
            val size = parts.getOrNull(5)?.toLongOrNull() ?: 0L
            if (url.startsWith("http") && path.isNotBlank()) {
                out.add(OfflinePageRecord(id, title, url, path, savedAt, size))
            }
        }
        return out.sortedByDescending { it.savedAt }
    }

    fun recordSavedPage(
        title: String,
        url: String,
        filePath: String,
        isSecret: Boolean,
        sizeBytes: Long = 0L,
        nowMs: Long = System.currentTimeMillis()
    ): OfflinePageRecord? {
        if (isSecret || !url.startsWith("http") || filePath.isBlank()) return null
        val current = listPages().filterNot { it.url == url }.toMutableList()
        val rec = OfflinePageRecord(
            id = nowMs,
            title = title.replace("\t", " ").replace("\n", " ").ifBlank { url },
            url = url,
            filePath = filePath,
            savedAt = nowMs,
            sizeBytes = sizeBytes
        )
        current.add(0, rec)
        while (current.size > maxPages) current.removeAt(current.lastIndex)
        persist(current)
        return rec
    }

    fun deletePage(id: Long): OfflinePageRecord? {
        val all = listPages().toMutableList()
        val target = all.firstOrNull { it.id == id } ?: return null
        all.removeAll { it.id == id }
        persist(all)
        return target
    }

    private fun persist(list: List<OfflinePageRecord>) {
        val encoded = list.joinToString("\n") {
            "${it.id}\t${it.title}\t${it.url}\t${it.filePath}\t${it.savedAt}\t${it.sizeBytes}"
        }
        store.save(KEY_OFFLINE_PAGES, encoded)
    }

    fun saveWebViewArchive(
        context: Context,
        webView: WebView,
        tab: MihwarTab,
        onDone: (OfflinePageRecord?) -> Unit
    ) {
        if (tab.isSecret || !tab.url.startsWith("http")) {
            onDone(null)
            return
        }
        val dir = File(context.filesDir, "offline_pages").apply { mkdirs() }
        val now = System.currentTimeMillis()
        val outFile = File(dir, "page_$now.mht")
        runCatching {
            webView.saveWebArchive(outFile.absolutePath, false) { savedPath ->
                if (!savedPath.isNullOrBlank() && File(savedPath).exists()) {
                    val rec = recordSavedPage(
                        title = tab.title,
                        url = tab.url,
                        filePath = savedPath,
                        isSecret = false,
                        sizeBytes = File(savedPath).length(),
                        nowMs = now
                    )
                    onDone(rec)
                } else {
                    onDone(null)
                }
            }
        }.onFailure { onDone(null) }
    }
}
