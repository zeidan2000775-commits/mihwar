package com.mihwar.browser

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "bookmarks",
    indices = [
        Index(value = ["url"], unique = true),
        Index(value = ["title"]),
        Index(value = ["createdAt"])
    ]
)
data class BookmarkEntity(
    @PrimaryKey val url: String,
    val title: String,
    val createdAt: Long
)

@Entity(
    tableName = "history",
    indices = [
        Index(value = ["url"], unique = true),
        Index(value = ["title"]),
        Index(value = ["visitedAt"])
    ]
)
data class HistoryEntity(
    @PrimaryKey val url: String,
    val title: String,
    val visitedAt: Long
)

@Entity(
    tableName = "notes",
    indices = [
        Index(value = ["url"]),
        Index(value = ["text"]),
        Index(value = ["createdAt"])
    ]
)
data class MemoryNoteEntity(
    @PrimaryKey val id: Long,
    val text: String,
    val url: String,
    val createdAt: Long
)

@Entity(
    tableName = "downloads",
    indices = [
        Index(value = ["url"]),
        Index(value = ["createdAt"]),
        Index(value = ["status"])
    ]
)
data class DownloadEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val fileName: String,
    val url: String,
    val sourceHost: String = "",
    val mimeType: String,
    val status: String = DownloadStatus.COMPLETED.name,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val systemDownloadId: Long = -1L,
    val localUri: String = "",
    val refererUrl: String = "",
    val userAgent: String = "",
    val createdAt: Long
)
