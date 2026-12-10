package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MotionPhotosOn
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.data.local.DownloadEntity
import com.example.data.model.DownloadStatus
import com.example.data.model.MediaFormat
import com.example.data.model.formatBytes
import com.example.data.model.formatSpeed

private enum class LibraryFilter(val label: String) {
    ALL("Semua"),
    ACTIVE("Aktif"),
    VIDEO("Video"),
    IMAGE("Gambar"),
    LIVE_PHOTO("Foto Live"),
    AUDIO("Audio")
}

@Composable
fun LibraryScreen(
    downloads: List<DownloadEntity>,
    onCancelDownload: (String) -> Unit,
    onDeleteItem: (String) -> Unit,
    onClearFinished: () -> Unit,
    onGoToDownload: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var selectedFilter by remember { mutableStateOf(LibraryFilter.ALL) }

    val filtered = remember(downloads, selectedFilter) {
        when (selectedFilter) {
            LibraryFilter.ALL -> downloads
            LibraryFilter.ACTIVE -> downloads.filter {
                it.status == DownloadStatus.DOWNLOADING.name ||
                    it.status == DownloadStatus.QUEUED.name ||
                    it.status == DownloadStatus.EXTRACTING_AUDIO.name ||
                    it.status == DownloadStatus.BUILDING_LIVE_PHOTO.name ||
                    it.status == DownloadStatus.MUXING_VIDEO.name
            }
            LibraryFilter.VIDEO -> downloads.filter { it.format == MediaFormat.MP4.name }
            LibraryFilter.IMAGE -> downloads.filter { it.format == MediaFormat.IMAGE.name }
            LibraryFilter.LIVE_PHOTO -> downloads.filter { it.format == MediaFormat.LIVE_PHOTO.name }
            LibraryFilter.AUDIO -> downloads.filter { it.format == MediaFormat.MP3.name }
        }
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxSize()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.library_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground
                )

                if (downloads.any { it.status == DownloadStatus.COMPLETED.name || it.status == DownloadStatus.FAILED.name }) {
                    TextButton(
                        onClick = onClearFinished,
                        modifier = Modifier.testTag("clear_history_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DeleteSweep,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Bersihkan")
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LibraryFilter.entries.forEach { filter ->
                    FilterChip(
                        selected = selectedFilter == filter,
                        onClick = { selectedFilter = filter },
                        label = { Text(filter.label) },
                        modifier = Modifier.testTag("filter_${filter.name.lowercase()}")
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (filtered.isEmpty()) {
                EmptyLibraryState(
                    onGoToDownload = onGoToDownload,
                    modifier = Modifier.weight(1f)
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(filtered, key = { it.id }) { item ->
                        val mimeType = resolveMimeType(item)
                        DownloadHistoryCard(
                            item = item,
                            onOpen = {
                                val uriStr = item.contentUri ?: return@DownloadHistoryCard
                                val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                                    setDataAndType(Uri.parse(uriStr), mimeType)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                runCatching { context.startActivity(viewIntent) }
                            },
                            onShare = {
                                val uriStr = item.contentUri ?: return@DownloadHistoryCard
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = mimeType
                                    putExtra(Intent.EXTRA_STREAM, Uri.parse(uriStr))
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                runCatching {
                                    context.startActivity(Intent.createChooser(shareIntent, "Bagikan Media"))
                                }
                            },
                            onCancel = { onCancelDownload(item.id) },
                            onDelete = { onDeleteItem(item.id) }
                        )
                    }
                }
            }
        }
    }
}

private fun resolveMimeType(item: DownloadEntity): String {
    return when {
        item.format == MediaFormat.MP3.name -> "audio/*"
        item.format == MediaFormat.IMAGE.name -> "image/*"
        item.format == MediaFormat.LIVE_PHOTO.name &&
            (item.fileExtension.equals("jpg", ignoreCase = true) ||
                item.fileExtension.equals("gif", ignoreCase = true)) -> "image/*"
        else -> "video/*"
    }
}

@Composable
private fun DownloadHistoryCard(
    item: DownloadEntity,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit
) {
    val isActive = item.status == DownloadStatus.DOWNLOADING.name ||
        item.status == DownloadStatus.QUEUED.name ||
        item.status == DownloadStatus.EXTRACTING_AUDIO.name ||
        item.status == DownloadStatus.BUILDING_LIVE_PHOTO.name ||
        item.status == DownloadStatus.MUXING_VIDEO.name
    val isCompleted = item.status == DownloadStatus.COMPLETED.name
    val isAudio = item.format == MediaFormat.MP3.name
    val isImage = item.format == MediaFormat.IMAGE.name ||
        (item.format == MediaFormat.LIVE_PHOTO.name &&
            (item.fileExtension.equals("jpg", ignoreCase = true) ||
                item.fileExtension.equals("gif", ignoreCase = true)))

    val savedFolder = when {
        isAudio -> "Music/ClipFetch"
        isImage -> "Pictures/ClipFetch"
        else -> "Movies/ClipFetch"
    }

    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("history_item_${item.id}")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    contentAlignment = Alignment.Center
                ) {
                    if (!item.thumbnailUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = item.thumbnailUrl,
                            contentDescription = item.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(
                            imageVector = when (item.format) {
                                MediaFormat.MP3.name -> Icons.Filled.MusicNote
                                MediaFormat.IMAGE.name -> Icons.Filled.Image
                                MediaFormat.LIVE_PHOTO.name -> Icons.Filled.MotionPhotosOn
                                else -> Icons.Filled.VideoFile
                            },
                            contentDescription = null,
                            tint = if (isAudio) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Text(
                                text = "${item.platform} • ${item.fileExtension.uppercase()}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh
                        ) {
                            Text(
                                text = item.qualityLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                        if (item.isNoWatermark) {
                            Icon(
                                imageVector = Icons.Filled.Verified,
                                contentDescription = "Tanpa Watermark",
                                tint = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }

                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    Text(
                        text = when (item.status) {
                            DownloadStatus.COMPLETED.name -> "${formatBytes(item.totalBytes)} • Tersimpan di $savedFolder"
                            DownloadStatus.FAILED.name -> item.errorMessage ?: "Gagal mengunduh"
                            DownloadStatus.CANCELLED.name -> "Dibatalkan"
                            DownloadStatus.EXTRACTING_AUDIO.name -> "Mengekstrak trek audio HQ…"
                            DownloadStatus.BUILDING_LIVE_PHOTO.name -> "Merakit Foto Live Android…"
                            DownloadStatus.MUXING_VIDEO.name -> "Menggabungkan video & audio HD…"
                            else -> "${formatBytes(item.downloadedBytes)} / ${formatBytes(item.totalBytes)} • ${formatSpeed(item.speedBytesPerSec)}"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (item.status == DownloadStatus.FAILED.name) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                IconButton(onClick = if (isActive) onCancel else onDelete) {
                    Icon(
                        imageVector = if (isActive) Icons.Filled.Close else Icons.Filled.DeleteOutline,
                        contentDescription = if (isActive) "Batalkan" else "Hapus"
                    )
                }
            }

            if (isActive) {
                val progress = if (item.totalBytes > 0L) {
                    (item.downloadedBytes.toFloat() / item.totalBytes.toFloat()).coerceIn(0f, 1f)
                } else 0f
                val isProcessing = item.status == DownloadStatus.EXTRACTING_AUDIO.name ||
                    item.status == DownloadStatus.BUILDING_LIVE_PHOTO.name ||
                    item.status == DownloadStatus.MUXING_VIDEO.name
                if (isProcessing || item.totalBytes <= 0L) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(CircleShape)
                    )
                } else {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(CircleShape)
                    )
                }
            }

            if (isCompleted && !item.contentUri.isNullOrBlank()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onOpen,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Icon(
                            imageVector = if (isImage) Icons.Filled.Image else Icons.Filled.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (isImage) "Lihat" else "Putar")
                    }
                    OutlinedButton(
                        onClick = onShare,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Share,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Bagikan")
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyLibraryState(
    onGoToDownload: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Image(
            painter = painterResource(id = R.drawable.img_hero_banner),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth(0.8f)
                .height(140.dp)
                .clip(MaterialTheme.shapes.large)
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = stringResource(R.string.library_empty_title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.library_empty_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(18.dp))
        Button(
            onClick = onGoToDownload,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.height(48.dp)
        ) {
            Text("Mulai Unduh Sekarang")
        }
    }
}
