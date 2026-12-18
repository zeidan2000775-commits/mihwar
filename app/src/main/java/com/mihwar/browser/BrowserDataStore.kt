package com.mihwar.browser

import org.json.JSONArray
import org.json.JSONObject

data class BookmarkItem(val title: String, val url: String, val createdAt: Long)
data class HistoryItem(val title: String, val url: String, val visitedAt: Long)
data class MemoryNoteItem(val id: Long, val text: String, val url: String, val createdAt: Long)
data class DownloadRecord(val fileName: String, val url: String, val mimeType: String, val createdAt: Long)

/**
 * F17 & F18: Structured persistence for Bookmarks, 500-entry timestamped History,
 * editable/searchable Personal Memory Notes, and In-App Downloads History.
 */
class BrowserDataStore(private val store: MihwarMemoryStore) {
    companion object {
        private const val MAX_HISTORY = 500
    }

    // ---------- BOOKMARKS ----------
    fun loadBookmarks(): MutableList<BookmarkItem> {
        val out = mutableListOf<BookmarkItem>()
        val raw = store.load("bookmarks_v9", "[]")
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(BookmarkItem(o.optString("t"), o.optString("u"), o.optLong("ts", 0L)))
            }
        } catch (_: Exception) {}
        return out
    }

    fun isBookmarked(url: String): Boolean = loadBookmarks().any { it.url == url }

    fun toggleBookmark(title: String, url: String): Boolean {
        val list = loadBookmarks()
        val existing = list.indexOfFirst { it.url == url }
        val added = if (existing >= 0) {
            list.removeAt(existing)
            false
        } else {
            list.add(0, BookmarkItem(title.ifBlank { url }, url, System.currentTimeMillis()))
            true
        }
        saveBookmarks(list)
        return added
    }

    fun deleteBookmark(url: String) {
        val list = loadBookmarks()
        list.removeAll { it.url == url }
        saveBookmarks(list)
    }

    private fun saveBookmarks(list: List<BookmarkItem>) {
        val arr = JSONArray()
        list.forEach { b ->
            arr.put(JSONObject().apply { put("t", b.title); put("u", b.url); put("ts", b.createdAt) })
        }
        store.save("bookmarks_v9", arr.toString())
    }

    // ---------- HISTORY (500 entries + timestamps + search + delete) ----------
    fun loadHistory(): MutableList<HistoryItem> {
        val out = mutableListOf<HistoryItem>()
        val raw = store.load("history_v9", "")
        if (raw.isNotBlank()) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    out.add(HistoryItem(o.optString("t"), o.optString("u"), o.optLong("ts", 0L)))
                }
            } catch (_: Exception) {}
        } else {
            // Migrate legacy v8 history cleanly
            val legacy = store.load("history_v8", "[]")
            try {
                val arr = JSONArray(legacy)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    out.add(HistoryItem(o.optString("t"), o.optString("u"), System.currentTimeMillis()))
                }
            } catch (_: Exception) {}
        }
        return out
    }

    fun addHistory(title: String, url: String) {
        val list = loadHistory()
        list.removeAll { it.url == url }
        list.add(0, HistoryItem(title.ifBlank { url }, url, System.currentTimeMillis()))
        val trimmed = if (list.size > MAX_HISTORY) list.subList(0, MAX_HISTORY) else list
        saveHistory(trimmed)
    }

    fun deleteHistoryUrl(url: String) {
        val list = loadHistory()
        list.removeAll { it.url == url }
        saveHistory(list)
    }

    fun clearHistory() {
        store.save("history_v9", "[]")
        store.save("history_v8", "[]")
    }

    private fun saveHistory(list: List<HistoryItem>) {
        val arr = JSONArray()
        list.forEach { h ->
            arr.put(JSONObject().apply { put("t", h.title); put("u", h.url); put("ts", h.visitedAt) })
        }
        store.save("history_v9", arr.toString())
    }

    // ---------- PERSONAL MEMORY NOTES (edit/delete/search/export/open URL) ----------
    fun loadNotes(): MutableList<MemoryNoteItem> {
        val out = mutableListOf<MemoryNoteItem>()
        val raw = store.load("personal_memory_v9", "")
        if (raw.isNotBlank()) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    out.add(MemoryNoteItem(o.optLong("id", i.toLong()), o.optString("txt"), o.optString("u"), o.optLong("ts", 0L)))
                }
            } catch (_: Exception) {}
        } else {
            // Migrate legacy string notes
            val legacy = store.load("personal_memory_v8", "[]")
            try {
                val arr = JSONArray(legacy)
                for (i in 0 until arr.length()) {
                    out.add(MemoryNoteItem(System.currentTimeMillis() + i, arr.getString(i), "", System.currentTimeMillis()))
                }
            } catch (_: Exception) {}
        }
        return out
    }

    fun addNote(text: String, url: String = "") {
        val list = loadNotes()
        list.add(0, MemoryNoteItem(System.currentTimeMillis(), text, url, System.currentTimeMillis()))
        saveNotes(list)
    }

    fun updateNote(id: Long, newText: String) {
        val list = loadNotes()
        val idx = list.indexOfFirst { it.id == id }
        if (idx >= 0) {
            list[idx] = list[idx].copy(text = newText)
            saveNotes(list)
        }
    }

    fun deleteNote(id: Long) {
        val list = loadNotes()
        list.removeAll { it.id == id }
        saveNotes(list)
    }

    fun exportNotesText(): String {
        val list = loadNotes()
        if (list.isEmpty()) return ""
        return list.joinToString("\n\n---\n\n") { n ->
            if (n.url.isNotBlank()) "${n.text}\n${n.url}" else n.text
        }
    }

    private fun saveNotes(list: List<MemoryNoteItem>) {
        val arr = JSONArray()
        list.forEach { n ->
            arr.put(JSONObject().apply { put("id", n.id); put("txt", n.text); put("u", n.url); put("ts", n.createdAt) })
        }
        store.save("personal_memory_v9", arr.toString())
    }

    // ---------- IN-APP DOWNLOADS HISTORY ----------
    fun loadDownloads(): MutableList<DownloadRecord> {
        val out = mutableListOf<DownloadRecord>()
        val raw = store.load("downloads_v9", "[]")
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(DownloadRecord(o.optString("n"), o.optString("u"), o.optString("m"), o.optLong("ts", 0L)))
            }
        } catch (_: Exception) {}
        return out
    }

    fun addDownload(fileName: String, url: String, mimeType: String) {
        val list = loadDownloads()
        list.add(0, DownloadRecord(fileName, url, mimeType, System.currentTimeMillis()))
        val trimmed = if (list.size > 100) list.subList(0, 100) else list
        val arr = JSONArray()
        trimmed.forEach { d ->
            arr.put(JSONObject().apply { put("n", d.fileName); put("u", d.url); put("m", d.mimeType); put("ts", d.createdAt) })
        }
        store.save("downloads_v9", arr.toString())
    }
}
