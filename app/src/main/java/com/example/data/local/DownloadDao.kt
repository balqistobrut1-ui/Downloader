package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<DownloadEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: DownloadEntity)

    @Query(
        "UPDATE downloads SET downloadedBytes = :downloadedBytes, totalBytes = :totalBytes, " +
            "speedBytesPerSec = :speedBytesPerSec, status = :status WHERE id = :id"
    )
    suspend fun updateProgress(
        id: String,
        downloadedBytes: Long,
        totalBytes: Long,
        speedBytesPerSec: Long,
        status: String
    )

    @Query(
        "UPDATE downloads SET status = :status, contentUri = :contentUri, " +
            "downloadedBytes = :totalBytes, totalBytes = :totalBytes, speedBytesPerSec = 0, " +
            "errorMessage = NULL WHERE id = :id"
    )
    suspend fun markCompleted(
        id: String,
        status: String,
        contentUri: String,
        totalBytes: Long
    )

    @Query("UPDATE downloads SET status = :status, speedBytesPerSec = 0, errorMessage = :errorMessage WHERE id = :id")
    suspend fun markFailed(id: String, status: String, errorMessage: String?)

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM downloads WHERE status = 'COMPLETED' OR status = 'FAILED' OR status = 'CANCELLED'")
    suspend fun clearFinished()
}
