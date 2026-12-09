package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey val id: String,
    val title: String,
    val authorName: String,
    val platform: String,
    val originalUrl: String,
    val thumbnailUrl: String?,
    val format: String,
    val qualityLabel: String,
    val fileExtension: String,
    val fileName: String,
    val contentUri: String?,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val speedBytesPerSec: Long,
    val status: String,
    val isNoWatermark: Boolean,
    val errorMessage: String?,
    val createdAt: Long
)
