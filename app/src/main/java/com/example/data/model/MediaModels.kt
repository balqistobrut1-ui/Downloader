package com.example.data.model

import java.util.Locale

enum class SocialPlatform(val displayName: String, val shortLabel: String) {
    TIKTOK("TikTok", "TT"),
    INSTAGRAM("Instagram", "IG"),
    PINTEREST("Pinterest", "PIN"),
    BSTATION("Bstation / Bilibili", "BILI"),
    X_TWITTER("X / Twitter", "X"),
    REDDIT("Reddit", "RD"),
    FACEBOOK("Facebook", "FB"),
    YOUTUBE("YouTube", "YT"),
    ADULT_VIDEO("Situs Video Dewasa", "18+"),
    DIRECT_MEDIA("Tautan Langsung", "URL"),
    UNKNOWN("Web Media", "WEB")
}

enum class MediaFormat(val label: String) {
    MP4("Video MP4"),
    MP3("Audio MP3"),
    IMAGE("Gambar / Foto"),
    LIVE_PHOTO("Foto Live")
}

enum class DownloadStatus {
    QUEUED,
    DOWNLOADING,
    EXTRACTING_AUDIO,
    BUILDING_LIVE_PHOTO,
    MUXING_VIDEO,
    COMPLETED,
    FAILED,
    CANCELLED
}

enum class ThemeMode(val label: String) {
    DARK("Gelap Studio"),
    LIGHT("Terang Bersih"),
    SYSTEM("Ikuti Sistem")
}

data class QualityOption(
    val id: String,
    val format: MediaFormat,
    val label: String,
    val subLabel: String,
    val resolutionOrBitrate: String,
    val downloadUrl: String,
    val fileExtension: String,
    val estimatedSizeBytes: Long? = null,
    val isNoWatermark: Boolean = true,
    val requiresAudioExtraction: Boolean = false,
    val stillImageUrlForLivePhoto: String? = null,
    val separateAudioUrlForMuxing: String? = null,
    val requestHeaders: Map<String, String> = emptyMap(),
    val previewUrl: String? = null,
    val isRecommended: Boolean = false
)

data class ResolvedMedia(
    val originalUrl: String,
    val platform: SocialPlatform,
    val title: String,
    val authorName: String,
    val authorHandle: String? = null,
    val thumbnailUrl: String? = null,
    val durationSeconds: Int? = null,
    val videoOptions: List<QualityOption> = emptyList(),
    val audioOptions: List<QualityOption> = emptyList(),
    val imageOptions: List<QualityOption> = emptyList(),
    val livePhotoOptions: List<QualityOption> = emptyList(),
    val isNoWatermarkVerified: Boolean = true,
    val sourceEngine: String
) {
    fun optionsFor(format: MediaFormat): List<QualityOption> = when (format) {
        MediaFormat.MP4 -> videoOptions
        MediaFormat.MP3 -> audioOptions
        MediaFormat.IMAGE -> imageOptions
        MediaFormat.LIVE_PHOTO -> livePhotoOptions
    }
}

fun formatBytes(bytes: Long?): String {
    if (bytes == null || bytes <= 0L) return "Ukuran otomatis"
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    val gb = mb / 1024.0
    return when {
        gb >= 1.0 -> String.format(Locale.US, "%.2f GB", gb)
        mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
        kb >= 1.0 -> String.format(Locale.US, "%.0f KB", kb)
        else -> "$bytes B"
    }
}

fun formatSpeed(bytesPerSec: Long): String {
    if (bytesPerSec <= 0L) return "0 KB/s"
    val kb = bytesPerSec / 1024.0
    val mb = kb / 1024.0
    return when {
        mb >= 1.0 -> String.format(Locale.US, "%.1f MB/s", mb)
        else -> String.format(Locale.US, "%.0f KB/s", kb)
    }
}

fun formatDuration(seconds: Int?): String {
    if (seconds == null || seconds <= 0) return "--:--"
    val mins = seconds / 60
    val secs = seconds % 60
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}
