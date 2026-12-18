package com.mihwar.browser

data class MigrationReport(
    val ran: Boolean,
    val succeeded: Boolean,
    val bookmarksMigrated: Int = 0,
    val historyMigrated: Int = 0,
    val notesMigrated: Int = 0,
    val downloadsMigrated: Int = 0,
    val errorMessage: String? = null
)

data class NonSensitiveBackupPayload(
    val bookmarks: List<BookmarkItem>,
    val notes: List<MemoryNoteItem>,
    val downloads: List<DownloadRecord>
)

/**
 * Pure-Kotlin JSON parser/serializer and safe one-time SharedPreferences -> Room migrator.
 * - Reads legacy keys (bookmarks_v9, history_v9/v8, personal_memory_v9/v8, downloads_v9) read-only.
 * - Cleans up legacy keys ONLY after Room persistence succeeds.
 * - On failure, preserves legacy keys intact and records retryable error state for recovery.
 */
object LegacyJsonMigrator {
    const val KEY_MIGRATION_VERSION = "room_migration_version"
    const val KEY_MIGRATION_FAILURES = "room_migration_failures"
    const val CURRENT_MIGRATION_VERSION = 1

    val LEGACY_KEYS = listOf(
        "bookmarks_v9",
        "history_v9",
        "history_v8",
        "personal_memory_v9",
        "personal_memory_v8",
        "downloads_v9"
    )

    fun migrateIfNeeded(
        store: KeyValueStore,
        bookmarkDao: BookmarkDao,
        historyDao: HistoryDao,
        noteDao: MemoryNoteDao,
        downloadDao: DownloadDao,
        nowProvider: () -> Long = { System.currentTimeMillis() }
    ): MigrationReport {
        if (store.loadInt(KEY_MIGRATION_VERSION, 0) >= CURRENT_MIGRATION_VERSION) {
            return MigrationReport(ran = false, succeeded = true)
        }
        return try {
            val now = nowProvider()
            val bookmarks = parseBookmarksJson(store.load("bookmarks_v9", ""))
            val historyRawV9 = store.load("history_v9", "")
            val history = if (historyRawV9.isNotBlank()) {
                parseHistoryJson(historyRawV9, now)
            } else {
                parseHistoryJson(store.load("history_v8", ""), now)
            }
            val notesRawV9 = store.load("personal_memory_v9", "")
            val notes = if (notesRawV9.isNotBlank()) {
                parseNotesV9Json(notesRawV9, now)
            } else {
                parseNotesV8StringArray(store.load("personal_memory_v8", ""), now)
            }
            val downloads = parseDownloadsJson(store.load("downloads_v9", ""), now)

            if (bookmarks.isNotEmpty()) bookmarkDao.upsertAll(bookmarks)
            if (history.isNotEmpty()) {
                historyDao.upsertAll(history)
                historyDao.trimToLimit(BrowserDataStore.MAX_HISTORY)
            }
            if (notes.isNotEmpty()) noteDao.upsertAll(notes)
            if (downloads.isNotEmpty()) {
                downloadDao.insertAll(downloads)
                downloadDao.trimToLimit(BrowserDataStore.MAX_DOWNLOADS)
            }

            // Mark migration complete and safely clean up legacy JSON keys only after success
            store.saveInt(KEY_MIGRATION_VERSION, CURRENT_MIGRATION_VERSION)
            store.saveInt(KEY_MIGRATION_FAILURES, 0)
            LEGACY_KEYS.forEach { store.remove(it) }

            MigrationReport(
                ran = true,
                succeeded = true,
                bookmarksMigrated = bookmarks.size,
                historyMigrated = history.size,
                notesMigrated = notes.size,
                downloadsMigrated = downloads.size
            )
        } catch (e: Exception) {
            // Recovery: preserve all legacy SharedPreferences keys untouched so next launch retries safely
            val prevFails = store.loadInt(KEY_MIGRATION_FAILURES, 0)
            store.saveInt(KEY_MIGRATION_FAILURES, prevFails + 1)
            MigrationReport(
                ran = true,
                succeeded = false,
                errorMessage = e.message ?: "migration_failed"
            )
        }
    }

    // ---------- Pure-Kotlin JSON Parsers (JVM-safe without android.jar org.json stubs) ----------
    fun parseBookmarksJson(raw: String): List<BookmarkEntity> {
        return extractObjects(raw).mapNotNull { fields ->
            val url = fields["u"]?.trim().orEmpty()
            if (url.isBlank()) return@mapNotNull null
            val title = fields["t"]?.ifBlank { url } ?: url
            val ts = fields["ts"]?.toLongOrNull() ?: 0L
            BookmarkEntity(url = url, title = title, createdAt = ts)
        }
    }

    fun parseHistoryJson(raw: String, defaultTs: Long): List<HistoryEntity> {
        return extractObjects(raw).mapNotNull { fields ->
            val url = fields["u"]?.trim().orEmpty()
            if (url.isBlank()) return@mapNotNull null
            val title = fields["t"]?.ifBlank { url } ?: url
            val ts = fields["ts"]?.toLongOrNull() ?: defaultTs
            HistoryEntity(url = url, title = title, visitedAt = ts)
        }
    }

    fun parseNotesV9Json(raw: String, defaultTs: Long): List<MemoryNoteEntity> {
        return extractObjects(raw).mapIndexedNotNull { idx, fields ->
            val text = fields["txt"]?.trim().orEmpty()
            if (text.isBlank()) return@mapIndexedNotNull null
            val id = fields["id"]?.toLongOrNull() ?: (defaultTs + idx)
            val url = fields["u"]?.trim().orEmpty()
            val ts = fields["ts"]?.toLongOrNull() ?: defaultTs
            MemoryNoteEntity(id = id, text = text, url = url, createdAt = ts)
        }
    }

    fun parseNotesV8StringArray(raw: String, defaultTs: Long): List<MemoryNoteEntity> {
        if (raw.isBlank() || !raw.trim().startsWith("[")) return emptyList()
        val strRegex = Regex("\"((?:\\\\.|[^\"\\\\])*)\"")
        val out = mutableListOf<MemoryNoteEntity>()
        strRegex.findAll(raw).forEachIndexed { idx, m ->
            val text = unescapeJson(m.groupValues[1]).trim()
            if (text.isNotEmpty()) {
                out.add(MemoryNoteEntity(id = defaultTs + idx, text = text, url = "", createdAt = defaultTs + idx))
            }
        }
        return out
    }

    fun parseDownloadsJson(raw: String, defaultTs: Long): List<DownloadEntity> {
        return extractObjects(raw).mapNotNull { fields ->
            val url = fields["u"]?.trim().orEmpty()
            val name = fields["n"]?.trim().orEmpty()
            if (name.isBlank() && url.isBlank()) return@mapNotNull null
            val mime = fields["m"]?.trim().orEmpty()
            val ts = fields["ts"]?.toLongOrNull() ?: defaultTs
            DownloadEntity(fileName = name.ifBlank { "file" }, url = url, mimeType = mime, createdAt = ts)
        }
    }

    // ---------- Export / Import Codec for Non-Sensitive Data ----------
    fun encodeBackupJson(payload: NonSensitiveBackupPayload): String {
        val sb = StringBuilder()
        sb.append("{\"schemaVersion\":1,\"bookmarks\":[")
        payload.bookmarks.forEachIndexed { i, b ->
            if (i > 0) sb.append(',')
            sb.append("{\"t\":\"").append(escapeJson(b.title))
                .append("\",\"u\":\"").append(escapeJson(b.url))
                .append("\",\"ts\":").append(b.createdAt).append('}')
        }
        sb.append("],\"notes\":[")
        payload.notes.forEachIndexed { i, n ->
            if (i > 0) sb.append(',')
            sb.append("{\"id\":").append(n.id)
                .append(",\"txt\":\"").append(escapeJson(n.text))
                .append("\",\"u\":\"").append(escapeJson(n.url))
                .append("\",\"ts\":").append(n.createdAt).append('}')
        }
        sb.append("],\"downloads\":[")
        payload.downloads.forEachIndexed { i, d ->
            if (i > 0) sb.append(',')
            sb.append("{\"n\":\"").append(escapeJson(d.fileName))
                .append("\",\"u\":\"").append(escapeJson(d.url))
                .append("\",\"m\":\"").append(escapeJson(d.mimeType))
                .append("\",\"ts\":").append(d.createdAt).append('}')
        }
        sb.append("]}")
        return sb.toString()
    }

    fun decodeBackupJson(raw: String, now: Long = System.currentTimeMillis()): NonSensitiveBackupPayload {
        val bookmarksBlock = extractArrayBlock(raw, "bookmarks")
        val notesBlock = extractArrayBlock(raw, "notes")
        val downloadsBlock = extractArrayBlock(raw, "downloads")
        return NonSensitiveBackupPayload(
            bookmarks = parseBookmarksJson(bookmarksBlock).map { BookmarkItem(it.title, it.url, it.createdAt) },
            notes = parseNotesV9Json(notesBlock, now).map { MemoryNoteItem(it.id, it.text, it.url, it.createdAt) },
            downloads = parseDownloadsJson(downloadsBlock, now).map { DownloadRecord(fileName = it.fileName, url = it.url, mimeType = it.mimeType, createdAt = it.createdAt) }
        )
    }

    private fun extractArrayBlock(raw: String, key: String): String {
        val marker = "\"$key\":"
        val idx = raw.indexOf(marker)
        if (idx == -1) return "[]"
        val start = raw.indexOf('[', idx + marker.length)
        if (start == -1) return "[]"
        var depth = 0
        var inStr = false
        var esc = false
        for (i in start until raw.length) {
            val ch = raw[i]
            if (esc) { esc = false; continue }
            if (ch == '\\' && inStr) { esc = true; continue }
            if (ch == '"') { inStr = !inStr; continue }
            if (!inStr) {
                if (ch == '[') depth++
                else if (ch == ']') {
                    depth--
                    if (depth == 0) return raw.substring(start, i + 1)
                }
            }
        }
        return "[]"
    }

    private fun extractObjects(raw: String): List<Map<String, String>> {
        if (raw.isBlank()) return emptyList()
        val objects = mutableListOf<Map<String, String>>()
        val objRegex = Regex("\\{[^{}]*\\}")
        val strFieldRegex = Regex("\"([a-zA-Z0-9_]+)\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
        val numFieldRegex = Regex("\"([a-zA-Z0-9_]+)\"\\s*:\\s*(-?\\d+)")
        for (m in objRegex.findAll(raw)) {
            val map = mutableMapOf<String, String>()
            for (f in strFieldRegex.findAll(m.value)) {
                map[f.groupValues[1]] = unescapeJson(f.groupValues[2])
            }
            for (f in numFieldRegex.findAll(m.value)) {
                map.putIfAbsent(f.groupValues[1], f.groupValues[2])
            }
            if (map.isNotEmpty()) objects.add(map)
        }
        return objects
    }

    private fun escapeJson(s: String): String = buildString(s.length) {
        for (ch in s) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
    }

    private fun unescapeJson(s: String): String = buildString(s.length) {
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch == '\\' && i + 1 < s.length) {
                when (val next = s[i + 1]) {
                    '\\' -> append('\\')
                    '"' -> append('"')
                    'n' -> append('\n')
                    'r' -> append('\r')
                    't' -> append('\t')
                    '/' -> append('/')
                    else -> append(next)
                }
                i += 2
            } else {
                append(ch)
                i++
            }
        }
    }
}
