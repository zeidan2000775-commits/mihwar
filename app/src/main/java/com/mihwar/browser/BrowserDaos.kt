package com.mihwar.browser

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface BookmarkDao {
    @Query(
        "SELECT * FROM bookmarks " +
            "WHERE (:query = '' OR title LIKE '%' || :query || '%' OR url LIKE '%' || :query || '%') " +
            "ORDER BY createdAt DESC LIMIT :limit OFFSET :offset"
    )
    fun getPage(query: String, limit: Int, offset: Int): List<BookmarkEntity>

    @Query("SELECT * FROM bookmarks ORDER BY createdAt DESC")
    fun getAll(): List<BookmarkEntity>

    @Query(
        "SELECT COUNT(*) FROM bookmarks " +
            "WHERE (:query = '' OR title LIKE '%' || :query || '%' OR url LIKE '%' || :query || '%')"
    )
    fun count(query: String): Int

    @Query("SELECT EXISTS(SELECT 1 FROM bookmarks WHERE url = :url)")
    fun exists(url: String): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(item: BookmarkEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertAll(items: List<BookmarkEntity>)

    @Query("DELETE FROM bookmarks WHERE url = :url")
    fun deleteByUrl(url: String)
}

@Dao
interface HistoryDao {
    @Query(
        "SELECT * FROM history " +
            "WHERE (:query = '' OR title LIKE '%' || :query || '%' OR url LIKE '%' || :query || '%') " +
            "ORDER BY visitedAt DESC LIMIT :limit OFFSET :offset"
    )
    fun getPage(query: String, limit: Int, offset: Int): List<HistoryEntity>

    @Query("SELECT * FROM history ORDER BY visitedAt DESC")
    fun getAll(): List<HistoryEntity>

    @Query(
        "SELECT COUNT(*) FROM history " +
            "WHERE (:query = '' OR title LIKE '%' || :query || '%' OR url LIKE '%' || :query || '%')"
    )
    fun count(query: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(item: HistoryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertAll(items: List<HistoryEntity>)

    @Query("DELETE FROM history WHERE url NOT IN (SELECT url FROM history ORDER BY visitedAt DESC LIMIT :maxRows)")
    fun trimToLimit(maxRows: Int)

    @Query("DELETE FROM history WHERE url = :url")
    fun deleteByUrl(url: String)

    @Query("DELETE FROM history")
    fun clearAll()
}

@Dao
interface MemoryNoteDao {
    @Query(
        "SELECT * FROM notes " +
            "WHERE (:query = '' OR text LIKE '%' || :query || '%' OR url LIKE '%' || :query || '%') " +
            "ORDER BY createdAt DESC LIMIT :limit OFFSET :offset"
    )
    fun getPage(query: String, limit: Int, offset: Int): List<MemoryNoteEntity>

    @Query("SELECT * FROM notes ORDER BY createdAt DESC")
    fun getAll(): List<MemoryNoteEntity>

    @Query(
        "SELECT COUNT(*) FROM notes " +
            "WHERE (:query = '' OR text LIKE '%' || :query || '%' OR url LIKE '%' || :query || '%')"
    )
    fun count(query: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(item: MemoryNoteEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertAll(items: List<MemoryNoteEntity>)

    @Query("UPDATE notes SET text = :newText WHERE id = :id")
    fun updateText(id: Long, newText: String)

    @Query("DELETE FROM notes WHERE id = :id")
    fun deleteById(id: Long)
}

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads ORDER BY createdAt DESC LIMIT :limit OFFSET :offset")
    fun getPage(limit: Int, offset: Int): List<DownloadEntity>

    @Query("SELECT * FROM downloads ORDER BY createdAt DESC")
    fun getAll(): List<DownloadEntity>

    @Query("SELECT fileName FROM downloads")
    fun getAllFileNames(): List<String>

    @Query("SELECT * FROM downloads WHERE status IN ('RUNNING', 'PAUSED') ORDER BY createdAt DESC")
    fun getActiveDownloads(): List<DownloadEntity>

    @Query("SELECT * FROM downloads WHERE id = :id LIMIT 1")
    fun getById(id: Long): DownloadEntity?

    @Query("SELECT COUNT(*) FROM downloads")
    fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insert(item: DownloadEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertAll(items: List<DownloadEntity>)

    @Query(
        "UPDATE downloads SET status = :status, downloadedBytes = :downloadedBytes, " +
            "totalBytes = :totalBytes, localUri = CASE WHEN :localUri != '' THEN :localUri ELSE localUri END " +
            "WHERE id = :id"
    )
    fun updateProgress(id: Long, status: String, downloadedBytes: Long, totalBytes: Long, localUri: String)

    @Query("UPDATE downloads SET status = :status WHERE id = :id")
    fun updateStatus(id: Long, status: String)

    @Query("DELETE FROM downloads WHERE id = :id")
    fun deleteById(id: Long)

    @Query("DELETE FROM downloads WHERE id NOT IN (SELECT id FROM downloads ORDER BY createdAt DESC LIMIT :maxRows)")
    fun trimToLimit(maxRows: Int)
}
