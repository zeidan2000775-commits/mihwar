package com.mihwar.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

private class FakeKvStore : KeyValueStore {
    val strings = mutableMapOf<String, String>()
    val ints = mutableMapOf<String, Int>()
    val bools = mutableMapOf<String, Boolean>()
    val sets = mutableMapOf<String, Set<String>>()

    override fun save(key: String, value: String) { strings[key] = value }
    override fun load(key: String, defaultVal: String): String = strings[key] ?: defaultVal
    override fun saveInt(key: String, value: Int) { ints[key] = value }
    override fun loadInt(key: String, defaultVal: Int): Int = ints[key] ?: defaultVal
    override fun saveBool(key: String, value: Boolean) { bools[key] = value }
    override fun loadBool(key: String, defaultVal: Boolean): Boolean = bools[key] ?: defaultVal
    override fun saveStringSet(key: String, values: Set<String>) { sets[key] = values }
    override fun loadStringSet(key: String): Set<String> = sets[key] ?: emptySet()
    override fun remove(key: String) { strings.remove(key); ints.remove(key); bools.remove(key); sets.remove(key) }
    override fun contains(key: String): Boolean = key in strings || key in ints || key in bools || key in sets
}

private class InMemoryBookmarkDao(private val failOnWrite: Boolean = false) : BookmarkDao {
    private val map = linkedMapOf<String, BookmarkEntity>()
    private fun filter(q: String) = map.values
        .filter { q.isEmpty() || it.title.contains(q, true) || it.url.contains(q, true) }
        .sortedByDescending { it.createdAt }

    override fun getPage(query: String, limit: Int, offset: Int): List<BookmarkEntity> =
        filter(query).drop(offset).take(limit)
    override fun getAll(): List<BookmarkEntity> = map.values.sortedByDescending { it.createdAt }
    override fun count(query: String): Int = filter(query).size
    override fun exists(url: String): Boolean = map.containsKey(url)
    override fun upsert(item: BookmarkEntity) { if (failOnWrite) error("disk_full"); map[item.url] = item }
    override fun upsertAll(items: List<BookmarkEntity>) { if (failOnWrite) error("disk_full"); items.forEach { map[it.url] = it } }
    override fun deleteByUrl(url: String) { map.remove(url) }
}

private class InMemoryHistoryDao : HistoryDao {
    private val map = linkedMapOf<String, HistoryEntity>()
    private fun filter(q: String) = map.values
        .filter { q.isEmpty() || it.title.contains(q, true) || it.url.contains(q, true) }
        .sortedByDescending { it.visitedAt }

    override fun getPage(query: String, limit: Int, offset: Int): List<HistoryEntity> =
        filter(query).drop(offset).take(limit)
    override fun getAll(): List<HistoryEntity> = map.values.sortedByDescending { it.visitedAt }
    override fun count(query: String): Int = filter(query).size
    override fun upsert(item: HistoryEntity) { map[item.url] = item }
    override fun upsertAll(items: List<HistoryEntity>) { items.forEach { map[it.url] = it } }
    override fun trimToLimit(maxRows: Int) {
        val keep = getAll().take(maxRows).map { it.url }.toSet()
        map.keys.retainAll(keep)
    }
    override fun deleteByUrl(url: String) { map.remove(url) }
    override fun clearAll() { map.clear() }
}

private class InMemoryNoteDao : MemoryNoteDao {
    private val map = linkedMapOf<Long, MemoryNoteEntity>()
    private fun filter(q: String) = map.values
        .filter { q.isEmpty() || it.text.contains(q, true) || it.url.contains(q, true) }
        .sortedByDescending { it.createdAt }

    override fun getPage(query: String, limit: Int, offset: Int): List<MemoryNoteEntity> =
        filter(query).drop(offset).take(limit)
    override fun getAll(): List<MemoryNoteEntity> = map.values.sortedByDescending { it.createdAt }
    override fun count(query: String): Int = filter(query).size
    override fun upsert(item: MemoryNoteEntity) { map[item.id] = item }
    override fun upsertAll(items: List<MemoryNoteEntity>) { items.forEach { map[it.id] = it } }
    override fun updateText(id: Long, newText: String) { map[id]?.let { map[id] = it.copy(text = newText) } }
    override fun deleteById(id: Long) { map.remove(id) }
}

private class InMemoryDownloadDao : DownloadDao {
    private var nextId = 1L
    private val list = mutableListOf<DownloadEntity>()
    override fun getPage(limit: Int, offset: Int): List<DownloadEntity> =
        list.sortedByDescending { it.createdAt }.drop(offset).take(limit)
    override fun getAll(): List<DownloadEntity> = list.sortedByDescending { it.createdAt }
    override fun getAllFileNames(): List<String> = list.map { it.fileName }
    override fun getActiveDownloads(): List<DownloadEntity> =
        list.filter { it.status == DownloadStatus.RUNNING.name || it.status == DownloadStatus.PAUSED.name }
    override fun getById(id: Long): DownloadEntity? = list.firstOrNull { it.id == id }
    override fun count(): Int = list.size
    override fun insert(item: DownloadEntity): Long {
        val assigned = if (item.id > 0L) item.id else nextId++
        list.removeAll { it.id == assigned }
        list.add(item.copy(id = assigned))
        return assigned
    }
    override fun insertAll(items: List<DownloadEntity>) { items.forEach { insert(it) } }
    override fun updateProgress(id: Long, status: String, downloadedBytes: Long, totalBytes: Long, localUri: String) {
        val idx = list.indexOfFirst { it.id == id }
        if (idx >= 0) {
            val cur = list[idx]
            list[idx] = cur.copy(
                status = status,
                downloadedBytes = downloadedBytes,
                totalBytes = totalBytes,
                localUri = if (localUri.isNotBlank()) localUri else cur.localUri
            )
        }
    }
    override fun updateStatus(id: Long, status: String) {
        val idx = list.indexOfFirst { it.id == id }
        if (idx >= 0) list[idx] = list[idx].copy(status = status)
    }
    override fun deleteById(id: Long) { list.removeAll { it.id == id } }
    override fun trimToLimit(maxRows: Int) {
        val keep = getAll().take(maxRows).map { it.id }.toSet()
        list.retainAll { it.id in keep }
    }
}

class BrowserStorageTest {

    private val directExecutor = Executor { it.run() }

    @Test
    fun legacySharedPrefsJsonMigratesCleanlyAndCleansOldKeys() {
        val kv = FakeKvStore()
        kv.save("bookmarks_v9", """[{"t":"Google","u":"https://google.com","ts":1000},{"t":"Wiki","u":"https://ar.wikipedia.org","ts":2000}]""")
        kv.save("history_v9", """[{"t":"Old","u":"https://old.com","ts":100},{"t":"New","u":"https://new.com","ts":300}]""")
        kv.save("personal_memory_v9", """[{"id":10,"txt":"ملاحظة مهمة","u":"https://example.com","ts":500}]""")
        kv.save("downloads_v9", """[{"n":"report.pdf","u":"https://a.com/r.pdf","m":"application/pdf","ts":900}]""")

        val bDao = InMemoryBookmarkDao()
        val hDao = InMemoryHistoryDao()
        val nDao = InMemoryNoteDao()
        val dDao = InMemoryDownloadDao()
        val repo = BrowserDataStore(bDao, hDao, nDao, dDao, kv, directExecutor)

        val report = repo.ensureMigratedSync()
        assertTrue(report.ran)
        assertTrue(report.succeeded)
        assertEquals(2, report.bookmarksMigrated)
        assertEquals(2, report.historyMigrated)
        assertEquals(1, report.notesMigrated)
        assertEquals(1, report.downloadsMigrated)

        // Old JSON keys must be cleaned up after successful migration
        LegacyJsonMigrator.LEGACY_KEYS.forEach { key -> assertFalse("Legacy key $key should be removed", kv.contains(key)) }
        assertEquals(LegacyJsonMigrator.CURRENT_MIGRATION_VERSION, kv.loadInt(LegacyJsonMigrator.KEY_MIGRATION_VERSION))

        // Ordering check: newest first
        val bm = repo.loadBookmarksPage()
        assertEquals("https://ar.wikipedia.org", bm.items[0].url)
        val hist = repo.loadHistoryPage()
        assertEquals("https://new.com", hist.items[0].url)
    }

    @Test
    fun migrationFailurePreservesLegacyDataForRecovery() {
        val kv = FakeKvStore()
        kv.save("bookmarks_v9", """[{"t":"Saved","u":"https://saved.com","ts":100}]""")

        val failingDao = InMemoryBookmarkDao(failOnWrite = true)
        val report = LegacyJsonMigrator.migrateIfNeeded(kv, failingDao, InMemoryHistoryDao(), InMemoryNoteDao(), InMemoryDownloadDao())

        assertTrue(report.ran)
        assertFalse(report.succeeded)
        // Legacy key MUST still exist so next attempt can recover without data loss
        assertTrue(kv.contains("bookmarks_v9"))
        assertEquals(0, kv.loadInt(LegacyJsonMigrator.KEY_MIGRATION_VERSION))
        assertEquals(1, kv.loadInt(LegacyJsonMigrator.KEY_MIGRATION_FAILURES))
    }

    @Test
    fun secretModeNeverRecordsHistory() {
        val kv = FakeKvStore().apply { saveInt(LegacyJsonMigrator.KEY_MIGRATION_VERSION, 1) }
        val hDao = InMemoryHistoryDao()
        val repo = BrowserDataStore(InMemoryBookmarkDao(), hDao, InMemoryNoteDao(), InMemoryDownloadDao(), kv, directExecutor)

        assertFalse(repo.addHistoryIfAllowed(isSecretTab = true, title = "Private", url = "https://private.example"))
        assertEquals(0, hDao.count(""))

        assertTrue(repo.addHistoryIfAllowed(isSecretTab = false, title = "Public", url = "https://public.example"))
        assertEquals(1, hDao.count(""))
    }

    @Test
    fun paginationSearchAndRetentionCapWorkCorrectly() {
        val kv = FakeKvStore().apply { saveInt(LegacyJsonMigrator.KEY_MIGRATION_VERSION, 1) }
        val hDao = InMemoryHistoryDao()
        val repo = BrowserDataStore(InMemoryBookmarkDao(), hDao, InMemoryNoteDao(), InMemoryDownloadDao(), kv, directExecutor)

        for (i in 1..550) {
            repo.addHistoryIfAllowed(false, "Page $i", "https://example.com/$i", visitedAt = i.toLong())
        }
        // 500-entry retention cap enforced
        assertEquals(BrowserDataStore.MAX_HISTORY, hDao.count(""))

        // Page 1 & Page 2 ordering
        val p1 = repo.loadHistoryPage(limit = 25, offset = 0)
        assertEquals(25, p1.items.size)
        assertTrue(p1.hasMore)
        assertEquals("Page 550", p1.items.first().title)

        val p2 = repo.loadHistoryPage(limit = 25, offset = 25)
        assertEquals("Page 525", p2.items.first().title)

        // Search query filtering
        val search = repo.loadHistoryPage(query = "Page 540", limit = 25, offset = 0)
        assertEquals(1, search.totalCount)
        assertEquals("https://example.com/540", search.items.first().url)
    }

    @Test
    fun backupExportImportAndLargeDatasetPerformance() {
        val kv = FakeKvStore().apply { saveInt(LegacyJsonMigrator.KEY_MIGRATION_VERSION, 1) }
        val repo = BrowserDataStore(InMemoryBookmarkDao(), InMemoryHistoryDao(), InMemoryNoteDao(), InMemoryDownloadDao(), kv, directExecutor)

        val startMs = System.currentTimeMillis()
        for (i in 1..1000) {
            repo.addNote("Note item $i", "https://notes.example/$i", now = i.toLong())
        }
        val page = repo.loadNotesPage(query = "item 99", limit = 25, offset = 0)
        val elapsedMs = System.currentTimeMillis() - startMs

        assertTrue(page.items.isNotEmpty())
        assertTrue("Large dataset query should remain fast (<1000ms), was ${elapsedMs}ms", elapsedMs < 1000L)

        // Backup export & import into a fresh repository
        repo.toggleBookmark("Mihwar", "https://mihwar.app")
        repo.addDownload("file.pdf", "https://mihwar.app/file.pdf", "application/pdf", now = 5000L)
        val json = repo.exportNonSensitiveBackupJson()

        val kv2 = FakeKvStore().apply { saveInt(LegacyJsonMigrator.KEY_MIGRATION_VERSION, 1) }
        val repo2 = BrowserDataStore(InMemoryBookmarkDao(), InMemoryHistoryDao(), InMemoryNoteDao(), InMemoryDownloadDao(), kv2, directExecutor)
        val imported = repo2.importNonSensitiveBackupJson(json)
        assertTrue(imported >= 1002)
        assertTrue(repo2.isBookmarked("https://mihwar.app"))
        assertEquals(1, repo2.loadDownloadsPage().totalCount)
    }
}
