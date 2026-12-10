package com.example.data.repository

import com.example.data.download.FastDownloadEngine
import com.example.data.local.DownloadDao
import com.example.data.local.DownloadEntity
import com.example.data.model.DownloadStatus
import com.example.data.model.QualityOption
import com.example.data.model.ResolvedMedia
import com.example.data.network.MediaResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class DownloadRepository(
    private val dao: DownloadDao,
    private val resolver: MediaResolver,
    private val downloadEngine: FastDownloadEngine
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<String, Job>()

    val downloadsFlow: Flow<List<DownloadEntity>> = dao.observeAll()

    suspend fun resolveLink(rawInput: String, customCobaltUrl: String): Result<ResolvedMedia> {
        return resolver.resolve(rawInput, customCobaltUrl)
    }

    fun startDownload(
        media: ResolvedMedia,
        option: QualityOption,
        multiThread: Boolean,
        threadCount: Int
    ): String {
        val downloadId = UUID.randomUUID().toString()
        val safeTitle = media.title
            .replace(Regex("[^a-zA-Z0-9._\\- ]"), "")
            .trim()
            .replace(Regex("\\s+"), "_")
            .take(40)
            .ifBlank { "ClipFetch" }
        val shortStamp = (System.currentTimeMillis() % 100000L)
        val fileName = "${safeTitle}_${option.resolutionOrBitrate}_$shortStamp.${option.fileExtension}"

        val entity = DownloadEntity(
            id = downloadId,
            title = if (media.imageOptions.size > 1 && option.format == com.example.data.model.MediaFormat.IMAGE) {
                "${media.title} (${option.label})"
            } else {
                media.title
            },
            authorName = media.authorName,
            platform = media.platform.displayName,
            originalUrl = media.originalUrl,
            thumbnailUrl = option.previewUrl ?: media.thumbnailUrl,
            format = option.format.name,
            qualityLabel = option.label,
            fileExtension = option.fileExtension,
            fileName = fileName,
            contentUri = null,
            totalBytes = option.estimatedSizeBytes ?: 0L,
            downloadedBytes = 0L,
            speedBytesPerSec = 0L,
            status = DownloadStatus.QUEUED.name,
            isNoWatermark = option.isNoWatermark,
            errorMessage = null,
            createdAt = System.currentTimeMillis()
        )

        val job = scope.launch {
            dao.upsert(entity)
            try {
                val result = downloadEngine.downloadAndSave(
                    fileName = fileName,
                    option = option,
                    multiThread = multiThread,
                    threadCount = threadCount,
                    onProgress = { progress ->
                        dao.updateProgress(
                            id = downloadId,
                            downloadedBytes = progress.downloadedBytes,
                            totalBytes = progress.totalBytes.coerceAtLeast(progress.downloadedBytes),
                            speedBytesPerSec = progress.speedBytesPerSec,
                            status = DownloadStatus.DOWNLOADING.name
                        )
                    },
                    onExtractingAudio = {
                        dao.updateProgress(
                            id = downloadId,
                            downloadedBytes = entity.totalBytes,
                            totalBytes = entity.totalBytes,
                            speedBytesPerSec = 0L,
                            status = DownloadStatus.EXTRACTING_AUDIO.name
                        )
                    },
                    onBuildingLivePhoto = {
                        dao.updateProgress(
                            id = downloadId,
                            downloadedBytes = entity.totalBytes,
                            totalBytes = entity.totalBytes,
                            speedBytesPerSec = 0L,
                            status = DownloadStatus.BUILDING_LIVE_PHOTO.name
                        )
                    },
                    onMuxingVideo = {
                        dao.updateProgress(
                            id = downloadId,
                            downloadedBytes = entity.totalBytes,
                            totalBytes = entity.totalBytes,
                            speedBytesPerSec = 0L,
                            status = DownloadStatus.MUXING_VIDEO.name
                        )
                    }
                )
                dao.markCompleted(
                    id = downloadId,
                    status = DownloadStatus.COMPLETED.name,
                    contentUri = result.contentUri.toString(),
                    totalBytes = result.fileSizeBytes
                )
            } catch (ce: CancellationException) {
                dao.markFailed(
                    id = downloadId,
                    status = DownloadStatus.CANCELLED.name,
                    errorMessage = "Unduhan dibatalkan"
                )
            } catch (e: Exception) {
                dao.markFailed(
                    id = downloadId,
                    status = DownloadStatus.FAILED.name,
                    errorMessage = e.message ?: "Gagal mengunduh media"
                )
            } finally {
                activeJobs.remove(downloadId)
            }
        }
        activeJobs[downloadId] = job
        return downloadId
    }

    fun cancelDownload(id: String) {
        activeJobs[id]?.cancel()
    }

    suspend fun deleteHistoryItem(id: String) {
        activeJobs[id]?.cancel()
        dao.deleteById(id)
    }

    suspend fun clearFinishedHistory() {
        dao.clearFinished()
    }
}
