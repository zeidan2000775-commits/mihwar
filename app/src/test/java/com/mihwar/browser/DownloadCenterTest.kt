package com.mihwar.browser

import android.app.DownloadManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

class DownloadCenterTest {

    private val directExecutor = Executor { it.run() }

    @Test
    fun resolveMetaParsesContentDispositionMimeAndDangerousExtensions() {
        val pdfMeta = DownloadHelper.resolveMeta(
            url = "https://cdn.example.com/download?id=42",
            contentDisposition = "attachment; filename=\"monthly_report.pdf\"",
            providedMime = "application/octet-stream",
            refererUrl = "https://portal.example.com/files"
        )
        assertEquals("monthly_report.pdf", pdfMeta.fileName)
        assertEquals("application/pdf", pdfMeta.mimeType)
        assertEquals("pdf", pdfMeta.extension)
        assertEquals("portal.example.com", pdfMeta.sourceHost)
        assertFalse(pdfMeta.isDangerous)

        val apkMeta = DownloadHelper.resolveMeta(
            url = "https://files.example.com/app-release.apk",
            contentDisposition = null,
            providedMime = null
        )
        assertEquals("app-release.apk", apkMeta.fileName)
        assertEquals("application/vnd.android.package-archive", apkMeta.mimeType)
        assertTrue(apkMeta.isDangerous)
    }

    @Test
    fun duplicateFileNamesAutoIncrementCleanly() {
        val existing = listOf("report.pdf", "report (1).pdf", "photo.jpg")
        assertEquals("report (2).pdf", DownloadHelper.resolveUniqueFileName("report.pdf", existing))
        assertEquals("photo (1).jpg", DownloadHelper.resolveUniqueFileName("PHOTO.JPG", existing))
        assertEquals("fresh.png", DownloadHelper.resolveUniqueFileName("fresh.png", existing))
    }

    @Test
    fun downloadUiStatesCoverEmptyLoadingContentAndError() {
        assertEquals(DownloadListUiState.LOADING, DownloadHelper.resolveUiState(isLoading = true, itemCount = 0, hasError = false))
        assertEquals(DownloadListUiState.EMPTY, DownloadHelper.resolveUiState(isLoading = false, itemCount = 0, hasError = false))
        assertEquals(DownloadListUiState.ERROR, DownloadHelper.resolveUiState(isLoading = false, itemCount = 0, hasError = true))
        assertEquals(DownloadListUiState.CONTENT, DownloadHelper.resolveUiState(isLoading = false, itemCount = 3, hasError = false))
    }

    @Test
    fun statusMappingProgressFormattingAndRetryFlowWork() {
        assertEquals(DownloadStatus.RUNNING, DownloadHelper.mapDownloadManagerStatus(DownloadManager.STATUS_RUNNING))
        assertEquals(DownloadStatus.PAUSED, DownloadHelper.mapDownloadManagerStatus(DownloadManager.STATUS_PAUSED))
        assertEquals(DownloadStatus.COMPLETED, DownloadHelper.mapDownloadManagerStatus(DownloadManager.STATUS_SUCCESSFUL))
        assertEquals(DownloadStatus.FAILED, DownloadHelper.mapDownloadManagerStatus(DownloadManager.STATUS_FAILED))

        assertEquals(50, DownloadHelper.computeProgressPercent(512L, 1024L))
        assertEquals(-1, DownloadHelper.computeProgressPercent(100L, -1L))
        assertEquals("1.00 MB", DownloadHelper.formatByteSize(1024L * 1024L))
    }

    @Test
    fun blobDownloadValidationBlocksOversizedMismatchedOriginAndDangerousExt() {
        // Mismatched origin rejected
        val badOrigin = SecurityGuard.validateBlobDownload(
            "https://evil.com", "https://trusted.com/page", "data:application/pdf;base64,JVBERi0=", "application/pdf", "doc.pdf"
        )
        assertFalse(badOrigin.allowed)

        // Dangerous .apk rejected
        val badExt = SecurityGuard.validateBlobDownload(
            "https://trusted.com", "https://trusted.com/page", "data:application/octet-stream;base64,UEsDBAo=", "application/octet-stream", "trojan.apk"
        )
        assertFalse(badExt.allowed)

        // Valid PDF from matching origin accepted
        val ok = SecurityGuard.validateBlobDownload(
            "https://trusted.com", "https://trusted.com/page", "data:application/pdf;base64,JVBERi0=", "application/pdf", "invoice.pdf"
        )
        assertTrue(ok.allowed)
        assertEquals("invoice.pdf", ok.sanitizedFileName)
    }

    @Test
    fun secretModeDownloadsDoNotLeakIntoNormalDownloadsHistory() {
        val kv = object : KeyValueStore {
            private val ints = mutableMapOf(LegacyJsonMigrator.KEY_MIGRATION_VERSION to 1)
            override fun save(key: String, value: String) {}
            override fun load(key: String, defaultVal: String) = defaultVal
            override fun saveInt(key: String, value: Int) { ints[key] = value }
            override fun loadInt(key: String, defaultVal: Int) = ints[key] ?: defaultVal
            override fun saveBool(key: String, value: Boolean) {}
            override fun loadBool(key: String, defaultVal: Boolean) = defaultVal
            override fun saveStringSet(key: String, values: Set<String>) {}
            override fun loadStringSet(key: String) = emptySet<String>()
            override fun remove(key: String) {}
            override fun contains(key: String) = false
        }
        val dDao = object : DownloadDao {
            val rows = mutableListOf<DownloadEntity>()
            override fun getPage(limit: Int, offset: Int) = rows.drop(offset).take(limit)
            override fun getAll() = rows.toList()
            override fun getAllFileNames() = rows.map { it.fileName }
            override fun getActiveDownloads() = rows.filter { it.status == DownloadStatus.RUNNING.name }
            override fun getById(id: Long) = rows.firstOrNull { it.id == id }
            override fun count() = rows.size
            override fun insert(item: DownloadEntity): Long { val id = (rows.size + 1).toLong(); rows.add(item.copy(id = id)); return id }
            override fun insertAll(items: List<DownloadEntity>) { items.forEach { insert(it) } }
            override fun updateProgress(id: Long, status: String, downloadedBytes: Long, totalBytes: Long, localUri: String) {}
            override fun updateStatus(id: Long, status: String) {}
            override fun deleteById(id: Long) { rows.removeAll { it.id == id } }
            override fun trimToLimit(maxRows: Int) {}
        }
        val noopB = object : BookmarkDao {
            override fun getPage(query: String, limit: Int, offset: Int) = emptyList<BookmarkEntity>()
            override fun getAll() = emptyList<BookmarkEntity>()
            override fun count(query: String) = 0
            override fun exists(url: String) = false
            override fun upsert(item: BookmarkEntity) {}
            override fun upsertAll(items: List<BookmarkEntity>) {}
            override fun deleteByUrl(url: String) {}
        }
        val noopH = object : HistoryDao {
            override fun getPage(query: String, limit: Int, offset: Int) = emptyList<HistoryEntity>()
            override fun getAll() = emptyList<HistoryEntity>()
            override fun count(query: String) = 0
            override fun upsert(item: HistoryEntity) {}
            override fun upsertAll(items: List<HistoryEntity>) {}
            override fun trimToLimit(maxRows: Int) {}
            override fun deleteByUrl(url: String) {}
            override fun clearAll() {}
        }
        val noopN = object : MemoryNoteDao {
            override fun getPage(query: String, limit: Int, offset: Int) = emptyList<MemoryNoteEntity>()
            override fun getAll() = emptyList<MemoryNoteEntity>()
            override fun count(query: String) = 0
            override fun upsert(item: MemoryNoteEntity) {}
            override fun upsertAll(items: List<MemoryNoteEntity>) {}
            override fun updateText(id: Long, newText: String) {}
            override fun deleteById(id: Long) {}
        }

        val repo = BrowserDataStore(noopB, noopH, noopN, dDao, kv, directExecutor)
        val secretId = repo.addDownload("secret.pdf", "https://private.test/secret.pdf", "application/pdf", isSecretTab = true)
        assertEquals(-1L, secretId)
        assertEquals(0, repo.loadDownloadsPage().totalCount)

        val normalId = repo.addDownload("public.pdf", "https://public.test/public.pdf", "application/pdf", isSecretTab = false)
        assertTrue(normalId > 0L)
        assertEquals(1, repo.loadDownloadsPage().totalCount)
    }
}
