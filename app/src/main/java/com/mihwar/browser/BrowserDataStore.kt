package com.mihwar.browser

import java.util.concurrent.Executor
import java.util.concurrent.Executors

data class BookmarkItem(val title: String, val url: String, val createdAt: Long)
data class HistoryItem(val title: String, val url: String, val visitedAt: Long)
data class MemoryNoteItem(val id: Long, val text: String, val url: String, val createdAt: Long)
data class DownloadRecord(
    val id: Long = 0L,
    val fileName: String,
    val url: String,
    val mimeType: String,
    val createdAt: Long,
    val sourceHost: String = "",
    val status: DownloadStatus = DownloadStatus.COMPLETED,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val systemDownloadId: Long = -1L,
    val localUri: String = "",
    val refererUrl: String = "",
    val userAgent: String = ""
)

data class PagedResult<T>(
    val items: List<T>,
    val totalCount: Int,
    val hasMore: Boolean
)

/**
 * Room-backed repository for Bookmarks, 500-entry History, Personal Memory Notes,
 * and Downloads History with indexed search, pagination, off-UI-thread execution,
 * safe legacy JSON migration, and non-sensitive backup export/import.
 */
class BrowserDataStore(
    private val bookmarkDao: BookmarkDao,
    private val historyDao: HistoryDao,
    private val noteDao: MemoryNoteDao,
    private val downloadDao: DownloadDao,
    private val legacyStore: KeyValueStore,
    private val ioExecutor: Executor = Executors.newSingleThreadExecutor()
) {
    constructor(db: MihwarDatabase, legacyStore: KeyValueStore) : this(
        bookmarkDao = db.bookmarkDao(),
        historyDao = db.historyDao(),
        noteDao = db.memoryNoteDao(),
        downloadDao = db.downloadDao(),
        legacyStore = legacyStore
    )

    companion object {
        const val MAX_HISTORY = 500
        const val MAX_DOWNLOADS = 100
        const val DEFAULT_PAGE_SIZE = 25
    }

    @Volatile
    private var migrationChecked = false

    fun runMigrationAsync(onDone: ((MigrationReport) -> Unit)? = null) {
        ioExecutor.execute {
            val report = ensureMigratedSync()
            onDone?.invoke(report)
        }
    }

    fun ensureMigratedSync(): MigrationReport {
        if (migrationChecked) return MigrationReport(ran = false, succeeded = true)
        synchronized(this) {
            if (migrationChecked) return MigrationReport(ran = false, succeeded = true)
            val report = LegacyJsonMigrator.migrateIfNeeded(
                store = legacyStore,
                bookmarkDao = bookmarkDao,
                historyDao = historyDao,
                noteDao = noteDao,
                downloadDao = downloadDao
            )
            if (report.succeeded) migrationChecked = true
            return report
        }
    }

    // ---------- BOOKMARKS (Indexed + Paginated + Async) ----------
    fun loadBookmarksPage(query: String = "", limit: Int = DEFAULT_PAGE_SIZE, offset: Int = 0): PagedResult<BookmarkItem> {
        ensureMigratedSync()
        val q = query.trim()
        val total = bookmarkDao.count(q)
        val rows = bookmarkDao.getPage(q, limit, offset).map { BookmarkItem(it.title, it.url, it.createdAt) }
        return PagedResult(rows, total, offset + rows.size < total)
    }

    fun loadBookmarksPageAsync(
        query: String = "",
        limit: Int = DEFAULT_PAGE_SIZE,
        offset: Int = 0,
        onResult: (PagedResult<BookmarkItem>) -> Unit
    ) = ioExecutor.execute { onResult(loadBookmarksPage(query, limit, offset)) }

    fun isBookmarked(url: String): Boolean {
        ensureMigratedSync()
        return bookmarkDao.exists(url)
    }

    fun isBookmarkedAsync(url: String, onResult: (Boolean) -> Unit) =
        ioExecutor.execute { onResult(isBookmarked(url)) }

    fun toggleBookmark(title: String, url: String): Boolean {
        ensureMigratedSync()
        return if (bookmarkDao.exists(url)) {
            bookmarkDao.deleteByUrl(url)
            false
        } else {
            bookmarkDao.upsert(BookmarkEntity(url = url, title = title.ifBlank { url }, createdAt = System.currentTimeMillis()))
            true
        }
    }

    fun toggleBookmarkAsync(title: String, url: String, onResult: (Boolean) -> Unit) =
        ioExecutor.execute { onResult(toggleBookmark(title, url)) }

    fun deleteBookmarkAsync(url: String, onDone: () -> Unit = {}) =
        ioExecutor.execute {
            ensureMigratedSync()
            bookmarkDao.deleteByUrl(url)
            onDone()
        }

    // ---------- HISTORY (500-entry cap + Secret Mode Guard + Paginated + Async) ----------
    fun loadHistoryPage(query: String = "", limit: Int = DEFAULT_PAGE_SIZE, offset: Int = 0): PagedResult<HistoryItem> {
        ensureMigratedSync()
        val q = query.trim()
        val total = historyDao.count(q)
        val rows = historyDao.getPage(q, limit, offset).map { HistoryItem(it.title, it.url, it.visitedAt) }
        return PagedResult(rows, total, offset + rows.size < total)
    }

    fun loadHistoryPageAsync(
        query: String = "",
        limit: Int = DEFAULT_PAGE_SIZE,
        offset: Int = 0,
        onResult: (PagedResult<HistoryItem>) -> Unit
    ) = ioExecutor.execute { onResult(loadHistoryPage(query, limit, offset)) }

    fun addHistoryIfAllowed(isSecretTab: Boolean, title: String, url: String, visitedAt: Long = System.currentTimeMillis()): Boolean {
        if (!SecurityGuard.shouldRecordHistory(isSecretTab, url)) return false
        ensureMigratedSync()
        historyDao.upsert(HistoryEntity(url = url, title = title.ifBlank { url }, visitedAt = visitedAt))
        historyDao.trimToLimit(MAX_HISTORY)
        return true
    }

    fun addHistoryAsync(isSecretTab: Boolean, title: String, url: String) {
        if (!SecurityGuard.shouldRecordHistory(isSecretTab, url)) return
        ioExecutor.execute { addHistoryIfAllowed(isSecretTab, title, url) }
    }

    fun deleteHistoryUrlAsync(url: String, onDone: () -> Unit = {}) =
        ioExecutor.execute {
            ensureMigratedSync()
            historyDao.deleteByUrl(url)
            onDone()
        }

    fun clearHistoryAsync(onDone: () -> Unit = {}) =
        ioExecutor.execute {
            ensureMigratedSync()
            historyDao.clearAll()
            onDone()
        }

    // ---------- PERSONAL MEMORY NOTES (Indexed + Paginated + Async + Export) ----------
    fun loadNotesPage(query: String = "", limit: Int = DEFAULT_PAGE_SIZE, offset: Int = 0): PagedResult<MemoryNoteItem> {
        ensureMigratedSync()
        val q = query.trim()
        val total = noteDao.count(q)
        val rows = noteDao.getPage(q, limit, offset).map { MemoryNoteItem(it.id, it.text, it.url, it.createdAt) }
        return PagedResult(rows, total, offset + rows.size < total)
    }

    fun loadNotesPageAsync(
        query: String = "",
        limit: Int = DEFAULT_PAGE_SIZE,
        offset: Int = 0,
        onResult: (PagedResult<MemoryNoteItem>) -> Unit
    ) = ioExecutor.execute { onResult(loadNotesPage(query, limit, offset)) }

    fun addNote(text: String, url: String = "", now: Long = System.currentTimeMillis()) {
        ensureMigratedSync()
        noteDao.upsert(MemoryNoteEntity(id = now, text = text, url = url, createdAt = now))
    }

    fun addNoteAsync(text: String, url: String = "", onDone: () -> Unit = {}) =
        ioExecutor.execute {
            addNote(text, url)
            onDone()
        }

    fun updateNoteAsync(id: Long, newText: String, onDone: () -> Unit = {}) =
        ioExecutor.execute {
            ensureMigratedSync()
            noteDao.updateText(id, newText)
            onDone()
        }

    fun deleteNoteAsync(id: Long, onDone: () -> Unit = {}) =
        ioExecutor.execute {
            ensureMigratedSync()
            noteDao.deleteById(id)
            onDone()
        }

    fun exportNotesText(): String {
        ensureMigratedSync()
        val list = noteDao.getAll()
        if (list.isEmpty()) return ""
        return list.joinToString("\n\n---\n\n") { n ->
            if (n.url.isNotBlank()) "${n.text}\n${n.url}" else n.text
        }
    }

    fun exportNotesTextAsync(onResult: (String) -> Unit) =
        ioExecutor.execute { onResult(exportNotesText()) }

    // ---------- IN-APP DOWNLOADS CENTER (Paginated + Progress + Status + Dedup) ----------
    private fun DownloadEntity.toRecord() = DownloadRecord(
        id = id,
        fileName = fileName,
        url = url,
        mimeType = mimeType,
        createdAt = createdAt,
        sourceHost = sourceHost.ifBlank { UrlResolver.extractHost(refererUrl).ifBlank { UrlResolver.extractHost(url) } },
        status = DownloadStatus.fromName(status),
        downloadedBytes = downloadedBytes,
        totalBytes = totalBytes,
        systemDownloadId = systemDownloadId,
        localUri = localUri,
        refererUrl = refererUrl,
        userAgent = userAgent
    )

    fun loadDownloadsPage(limit: Int = DEFAULT_PAGE_SIZE, offset: Int = 0): PagedResult<DownloadRecord> {
        ensureMigratedSync()
        val total = downloadDao.count()
        val rows = downloadDao.getPage(limit, offset).map { it.toRecord() }
        return PagedResult(rows, total, offset + rows.size < total)
    }

    fun loadDownloadsPageAsync(
        limit: Int = DEFAULT_PAGE_SIZE,
        offset: Int = 0,
        onResult: (PagedResult<DownloadRecord>) -> Unit
    ) = ioExecutor.execute { onResult(loadDownloadsPage(limit, offset)) }

    fun loadActiveDownloadsSync(): List<DownloadRecord> {
        ensureMigratedSync()
        return downloadDao.getActiveDownloads().map { it.toRecord() }
    }

    fun resolveUniqueDownloadNameSync(desiredName: String): String {
        ensureMigratedSync()
        return DownloadHelper.resolveUniqueFileName(desiredName, downloadDao.getAllFileNames())
    }

    fun addDownload(
        fileName: String,
        url: String,
        mimeType: String,
        now: Long = System.currentTimeMillis(),
        sourceHost: String = "",
        status: DownloadStatus = DownloadStatus.COMPLETED,
        downloadedBytes: Long = 0L,
        totalBytes: Long = -1L,
        systemDownloadId: Long = -1L,
        localUri: String = "",
        refererUrl: String = "",
        userAgent: String = "",
        isSecretTab: Boolean = false
    ): Long {
        // Security: Secret Mode downloads must NEVER leak into normal Downloads history
        if (isSecretTab) return -1L
        ensureMigratedSync()
        val insertedId = downloadDao.insert(
            DownloadEntity(
                fileName = fileName,
                url = url,
                sourceHost = sourceHost.ifBlank { UrlResolver.extractHost(refererUrl).ifBlank { UrlResolver.extractHost(url) } },
                mimeType = mimeType,
                status = status.name,
                downloadedBytes = downloadedBytes,
                totalBytes = totalBytes,
                systemDownloadId = systemDownloadId,
                localUri = localUri,
                refererUrl = refererUrl,
                userAgent = userAgent,
                createdAt = now
            )
        )
        downloadDao.trimToLimit(MAX_DOWNLOADS)
        return insertedId
    }

    fun addDownloadAsync(
        fileName: String,
        url: String,
        mimeType: String,
        sourceHost: String = "",
        status: DownloadStatus = DownloadStatus.COMPLETED,
        downloadedBytes: Long = 0L,
        totalBytes: Long = -1L,
        systemDownloadId: Long = -1L,
        localUri: String = "",
        refererUrl: String = "",
        userAgent: String = "",
        isSecretTab: Boolean = false,
        onInserted: (Long) -> Unit = {}
    ) = ioExecutor.execute {
        val id = addDownload(
            fileName = fileName,
            url = url,
            mimeType = mimeType,
            sourceHost = sourceHost,
            status = status,
            downloadedBytes = downloadedBytes,
            totalBytes = totalBytes,
            systemDownloadId = systemDownloadId,
            localUri = localUri,
            refererUrl = refererUrl,
            userAgent = userAgent,
            isSecretTab = isSecretTab
        )
        onInserted(id)
    }

    fun updateDownloadProgressAsync(
        id: Long,
        status: DownloadStatus,
        downloadedBytes: Long,
        totalBytes: Long,
        localUri: String = "",
        onDone: () -> Unit = {}
    ) = ioExecutor.execute {
        if (id > 0L) downloadDao.updateProgress(id, status.name, downloadedBytes, totalBytes, localUri)
        onDone()
    }

    fun updateDownloadStatusAsync(id: Long, status: DownloadStatus, onDone: () -> Unit = {}) =
        ioExecutor.execute {
            if (id > 0L) downloadDao.updateStatus(id, status.name)
            onDone()
        }

    fun deleteDownloadAsync(id: Long, onDone: () -> Unit = {}) =
        ioExecutor.execute {
            if (id > 0L) downloadDao.deleteById(id)
            onDone()
        }

    // ---------- NON-SENSITIVE DATA EXPORT / IMPORT ----------
    fun exportNonSensitiveBackupJson(): String {
        ensureMigratedSync()
        val payload = NonSensitiveBackupPayload(
            bookmarks = bookmarkDao.getAll().map { BookmarkItem(it.title, it.url, it.createdAt) },
            notes = noteDao.getAll().map { MemoryNoteItem(it.id, it.text, it.url, it.createdAt) },
            downloads = downloadDao.getAll().map { it.toRecord() }
        )
        return LegacyJsonMigrator.encodeBackupJson(payload)
    }

    fun exportNonSensitiveBackupJsonAsync(onResult: (String) -> Unit) =
        ioExecutor.execute { onResult(exportNonSensitiveBackupJson()) }

    fun importNonSensitiveBackupJson(rawJson: String): Int {
        ensureMigratedSync()
        val payload = LegacyJsonMigrator.decodeBackupJson(rawJson)
        val bEntities = payload.bookmarks.map { BookmarkEntity(it.url, it.title, it.createdAt) }
        val nEntities = payload.notes.map { MemoryNoteEntity(it.id, it.text, it.url, it.createdAt) }
        val dEntities = payload.downloads.map { DownloadEntity(fileName = it.fileName, url = it.url, mimeType = it.mimeType, createdAt = it.createdAt) }
        if (bEntities.isNotEmpty()) bookmarkDao.upsertAll(bEntities)
        if (nEntities.isNotEmpty()) noteDao.upsertAll(nEntities)
        if (dEntities.isNotEmpty()) {
            downloadDao.insertAll(dEntities)
            downloadDao.trimToLimit(MAX_DOWNLOADS)
        }
        return bEntities.size + nEntities.size + dEntities.size
    }

    fun importNonSensitiveBackupJsonAsync(rawJson: String, onResult: (Int) -> Unit) =
        ioExecutor.execute { onResult(importNonSensitiveBackupJson(rawJson)) }

    // ---------- UNIFIED LIBRARY SNAPSHOT (Off-UI-Thread) ----------
    fun loadUnifiedLibrarySnapshotAsync(
        onResult: (List<BookmarkItem>, List<HistoryItem>, List<MemoryNoteItem>) -> Unit
    ) = ioExecutor.execute {
        ensureMigratedSync()
        val bookmarks = bookmarkDao.getAll().map { BookmarkItem(it.title, it.url, it.createdAt) }
        val history = historyDao.getAll().map { HistoryItem(it.title, it.url, it.visitedAt) }
        val notes = noteDao.getAll().map { MemoryNoteItem(it.id, it.text, it.url, it.createdAt) }
        onResult(bookmarks, history, notes)
    }

}
