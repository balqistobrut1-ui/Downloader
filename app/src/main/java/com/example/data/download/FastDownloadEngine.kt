package com.example.data.download

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat as AndroidMediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.example.data.model.MediaFormat
import com.example.data.model.QualityOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

data class DownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long
)

data class CompletedFileResult(
    val contentUri: Uri,
    val fileSizeBytes: Long
)

class FastDownloadEngine(
    private val context: Context,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
) {
    companion object {
        private const val CHUNK_THRESHOLD_BYTES = 1_048_576L // 1 MB
        private const val BUFFER_SIZE = 64 * 1024 // 64 KB high-throughput buffer
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    }

    private enum class MediaStoreKind { VIDEO, AUDIO, IMAGE }

    suspend fun downloadAndSave(
        fileName: String,
        option: QualityOption,
        multiThread: Boolean,
        threadCount: Int,
        onProgress: suspend (DownloadProgress) -> Unit,
        onExtractingAudio: suspend () -> Unit,
        onBuildingLivePhoto: suspend () -> Unit,
        onMuxingVideo: suspend () -> Unit
    ): CompletedFileResult = withContext(Dispatchers.IO) {
        val stamp = System.currentTimeMillis()
        val tempDownloadFile = File(context.cacheDir, "dl_$stamp.tmp")
        val tempExtractedFile = File(context.cacheDir, "audio_$stamp.m4a")
        val tempStillImageFile = File(context.cacheDir, "still_$stamp.tmp")
        val tempLivePhotoFile = File(context.cacheDir, "live_$stamp.jpg")
        val tempSeparateAudioFile = File(context.cacheDir, "sepaudio_$stamp.m4a")
        val tempMuxedMp4File = File(context.cacheDir, "muxed_$stamp.mp4")

        try {
            val headers = option.requestHeaders
            val probe = probeRemoteFile(option.downloadUrl, headers)
            val totalBytes = probe.contentLength

            if (multiThread && probe.supportsRanges && totalBytes >= CHUNK_THRESHOLD_BYTES) {
                downloadMultiPart(
                    url = option.downloadUrl,
                    headers = headers,
                    destFile = tempDownloadFile,
                    totalBytes = totalBytes,
                    threads = threadCount.coerceIn(2, 6),
                    onProgress = onProgress
                )
            } else {
                downloadSingleStream(
                    url = option.downloadUrl,
                    headers = headers,
                    destFile = tempDownloadFile,
                    expectedTotalBytes = totalBytes,
                    onProgress = onProgress
                )
            }

            coroutineContext.ensureActive()

            val finalSourceFile: File
            val finalMimeType: String
            val storeKind: MediaStoreKind

            when {
                !option.separateAudioUrlForMuxing.isNullOrBlank() -> {
                    onMuxingVideo()
                    downloadSingleStream(
                        url = option.separateAudioUrlForMuxing,
                        headers = headers,
                        destFile = tempSeparateAudioFile,
                        expectedTotalBytes = -1L,
                        onProgress = {}
                    )
                    muxVideoAndAudioToMp4(
                        videoFile = tempDownloadFile,
                        audioFile = tempSeparateAudioFile,
                        destMp4 = tempMuxedMp4File
                    )
                    finalSourceFile = tempMuxedMp4File
                    finalMimeType = "video/mp4"
                    storeKind = MediaStoreKind.VIDEO
                }

                option.requiresAudioExtraction -> {
                    onExtractingAudio()
                    extractAudioTrackToM4a(tempDownloadFile, tempExtractedFile)
                    finalSourceFile = tempExtractedFile
                    finalMimeType = "audio/mp4"
                    storeKind = MediaStoreKind.AUDIO
                }

                !option.stillImageUrlForLivePhoto.isNullOrBlank() -> {
                    onBuildingLivePhoto()
                    downloadSingleStream(
                        url = option.stillImageUrlForLivePhoto,
                        headers = headers,
                        destFile = tempStillImageFile,
                        expectedTotalBytes = -1L,
                        onProgress = {}
                    )
                    buildMotionPhotoJpg(
                        stillImageFile = tempStillImageFile,
                        motionVideoFile = tempDownloadFile,
                        destMotionJpg = tempLivePhotoFile
                    )
                    finalSourceFile = tempLivePhotoFile
                    finalMimeType = "image/jpeg"
                    storeKind = MediaStoreKind.IMAGE
                }

                option.format == MediaFormat.IMAGE -> {
                    finalSourceFile = tempDownloadFile
                    finalMimeType = when (option.fileExtension.lowercase()) {
                        "png" -> "image/png"
                        "webp" -> "image/webp"
                        "gif" -> "image/gif"
                        else -> "image/jpeg"
                    }
                    storeKind = MediaStoreKind.IMAGE
                }

                option.format == MediaFormat.LIVE_PHOTO -> {
                    finalSourceFile = tempDownloadFile
                    if (option.fileExtension.equals("gif", ignoreCase = true)) {
                        finalMimeType = "image/gif"
                        storeKind = MediaStoreKind.IMAGE
                    } else {
                        finalMimeType = "video/mp4"
                        storeKind = MediaStoreKind.VIDEO
                    }
                }

                option.format == MediaFormat.MP3 -> {
                    finalSourceFile = tempDownloadFile
                    finalMimeType = when (option.fileExtension.lowercase()) {
                        "mp3" -> "audio/mpeg"
                        else -> "audio/mp4"
                    }
                    storeKind = MediaStoreKind.AUDIO
                }

                else -> {
                    finalSourceFile = tempDownloadFile
                    finalMimeType = "video/mp4"
                    storeKind = MediaStoreKind.VIDEO
                }
            }

            val savedUri = saveToMediaStore(
                sourceFile = finalSourceFile,
                displayName = fileName,
                mimeType = finalMimeType,
                kind = storeKind
            )

            CompletedFileResult(
                contentUri = savedUri,
                fileSizeBytes = finalSourceFile.length()
            )
        } finally {
            tempDownloadFile.delete()
            tempExtractedFile.delete()
            tempStillImageFile.delete()
            tempLivePhotoFile.delete()
            tempSeparateAudioFile.delete()
            tempMuxedMp4File.delete()
        }
    }

    private data class ProbeResult(
        val contentLength: Long,
        val supportsRanges: Boolean
    )

    private fun Request.Builder.applyHeaders(headers: Map<String, String>): Request.Builder {
        if (!headers.containsKey("User-Agent")) {
            header("User-Agent", USER_AGENT)
        }
        headers.forEach { (k, v) -> header(k, v) }
        return this
    }

    private fun probeRemoteFile(url: String, headers: Map<String, String>): ProbeResult {
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .applyHeaders(headers)
                .head()
                .build()
            client.newCall(req).execute().use { resp ->
                val len = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                val acceptRanges = resp.header("Accept-Ranges")?.equals("bytes", ignoreCase = true) == true
                ProbeResult(contentLength = len, supportsRanges = acceptRanges)
            }
        }.getOrDefault(ProbeResult(-1L, false))
    }

    private suspend fun downloadMultiPart(
        url: String,
        headers: Map<String, String>,
        destFile: File,
        totalBytes: Long,
        threads: Int,
        onProgress: suspend (DownloadProgress) -> Unit
    ) {
        RandomAccessFile(destFile, "rw").use { raf ->
            raf.setLength(totalBytes)
        }

        val downloadedCounter = AtomicLong(0L)
        val lastReportTime = AtomicLong(System.currentTimeMillis())
        val lastReportBytes = AtomicLong(0L)
        val chunkSize = totalBytes / threads

        coroutineScope {
            val jobs = (0 until threads).map { partIndex ->
                val start = partIndex * chunkSize
                val end = if (partIndex == threads - 1) totalBytes - 1 else (start + chunkSize - 1)
                async(Dispatchers.IO) {
                    val req = Request.Builder()
                        .url(url)
                        .applyHeaders(headers)
                        .header("Range", "bytes=$start-$end")
                        .get()
                        .build()

                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful && resp.code != 206) {
                            throw IllegalStateException("Server gagal mengirim segmen (HTTP ${resp.code})")
                        }
                        val stream = resp.body?.byteStream()
                            ?: throw IllegalStateException("Stream unduhan kosong")

                        RandomAccessFile(destFile, "rw").use { raf ->
                            raf.seek(start)
                            val buffer = ByteArray(BUFFER_SIZE)
                            while (true) {
                                coroutineContext.ensureActive()
                                val read = stream.read(buffer)
                                if (read == -1) break
                                raf.write(buffer, 0, read)

                                val totalSoFar = downloadedCounter.addAndGet(read.toLong())
                                val now = System.currentTimeMillis()
                                val prevTime = lastReportTime.get()
                                val elapsed = now - prevTime
                                if (elapsed >= 220L && lastReportTime.compareAndSet(prevTime, now)) {
                                    val prevBytes = lastReportBytes.getAndSet(totalSoFar)
                                    val speed = ((totalSoFar - prevBytes) * 1000L) / elapsed.coerceAtLeast(1L)
                                    onProgress(DownloadProgress(totalSoFar, totalBytes, speed))
                                }
                            }
                        }
                    }
                }
            }
            jobs.awaitAll()
        }

        onProgress(DownloadProgress(totalBytes, totalBytes, 0L))
    }

    private suspend fun downloadSingleStream(
        url: String,
        headers: Map<String, String>,
        destFile: File,
        expectedTotalBytes: Long,
        onProgress: suspend (DownloadProgress) -> Unit
    ) {
        val req = Request.Builder()
            .url(url)
            .applyHeaders(headers)
            .get()
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("Gagal mengunduh file (HTTP ${resp.code})")
            }
            val body = resp.body ?: throw IllegalStateException("Respons unduhan kosong")
            val totalBytes = body.contentLength().takeIf { it > 0 } ?: expectedTotalBytes

            body.byteStream().use { input ->
                FileOutputStream(destFile).use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    var downloaded = 0L
                    var lastReportTime = System.currentTimeMillis()
                    var lastReportBytes = 0L

                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read

                        val now = System.currentTimeMillis()
                        val elapsed = now - lastReportTime
                        if (elapsed >= 220L) {
                            val speed = ((downloaded - lastReportBytes) * 1000L) / elapsed.coerceAtLeast(1L)
                            onProgress(DownloadProgress(downloaded, totalBytes, speed))
                            lastReportTime = now
                            lastReportBytes = downloaded
                        }
                    }
                    output.flush()
                    onProgress(DownloadProgress(downloaded, totalBytes.coerceAtLeast(downloaded), 0L))
                }
            }
        }
    }

    /**
     * Muxes separate DASH video + audio streams (e.g. from Bstation/Bilibili) into a single MP4.
     */
    private fun muxVideoAndAudioToMp4(
        videoFile: File,
        audioFile: File,
        destMp4: File
    ) {
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null

        try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            var vTrackIdx = -1
            var vFormat: AndroidMediaFormat? = null
            for (i in 0 until videoExtractor.trackCount) {
                val fmt = videoExtractor.getTrackFormat(i)
                if (fmt.getString(AndroidMediaFormat.KEY_MIME).orEmpty().startsWith("video/")) {
                    vTrackIdx = i
                    vFormat = fmt
                    break
                }
            }
            if (vTrackIdx == -1 || vFormat == null) {
                throw IllegalStateException("Trek video tidak ditemukan untuk penggabungan MP4.")
            }
            videoExtractor.selectTrack(vTrackIdx)

            audioExtractor.setDataSource(audioFile.absolutePath)
            var aTrackIdx = -1
            var aFormat: AndroidMediaFormat? = null
            for (i in 0 until audioExtractor.trackCount) {
                val fmt = audioExtractor.getTrackFormat(i)
                if (fmt.getString(AndroidMediaFormat.KEY_MIME).orEmpty().startsWith("audio/")) {
                    aTrackIdx = i
                    aFormat = fmt
                    break
                }
            }

            muxer = MediaMuxer(destMp4.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val muxVideoTrack = muxer.addTrack(vFormat)
            val muxAudioTrack = if (aTrackIdx != -1 && aFormat != null) {
                audioExtractor.selectTrack(aTrackIdx)
                muxer.addTrack(aFormat)
            } else -1

            muxer.start()

            val buffer = ByteBuffer.allocate(1024 * 1024)
            val bufferInfo = MediaCodec.BufferInfo()

            while (true) {
                val size = videoExtractor.readSampleData(buffer, 0)
                if (size < 0) break
                bufferInfo.offset = 0
                bufferInfo.size = size
                bufferInfo.presentationTimeUs = videoExtractor.sampleTime
                bufferInfo.flags = videoExtractor.sampleFlags
                muxer.writeSampleData(muxVideoTrack, buffer, bufferInfo)
                videoExtractor.advance()
            }

            if (muxAudioTrack != -1) {
                while (true) {
                    val size = audioExtractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    bufferInfo.offset = 0
                    bufferInfo.size = size
                    bufferInfo.presentationTimeUs = audioExtractor.sampleTime
                    bufferInfo.flags = audioExtractor.sampleFlags
                    muxer.writeSampleData(muxAudioTrack, buffer, bufferInfo)
                    audioExtractor.advance()
                }
            }

            muxer.stop()
        } finally {
            runCatching { muxer?.release() }
            runCatching { videoExtractor.release() }
            runCatching { audioExtractor.release() }
        }
    }

    private fun buildMotionPhotoJpg(
        stillImageFile: File,
        motionVideoFile: File,
        destMotionJpg: File
    ) {
        val bitmap = BitmapFactory.decodeFile(stillImageFile.absolutePath)
            ?: throw IllegalStateException("Gagal memproses gambar dasar untuk Foto Live.")
        val jpegBuffer = ByteArrayOutputStream()
        try {
            bitmap.compress(Bitmap.CompressFormat.JPEG, 95, jpegBuffer)
        } finally {
            bitmap.recycle()
        }
        val cleanJpeg = jpegBuffer.toByteArray()
        if (cleanJpeg.size < 4 || cleanJpeg[0] != 0xFF.toByte() || cleanJpeg[1] != 0xD8.toByte()) {
            throw IllegalStateException("Format JPEG tidak valid untuk Foto Live.")
        }

        val videoLength = motionVideoFile.length()
        val xmpXml = """
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
             <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
              <rdf:Description rdf:about=""
                xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
                xmlns:Container="http://ns.google.com/photos/1.0/container/"
                xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
                GCamera:MotionPhoto="1"
                GCamera:MotionPhotoVersion="1"
                GCamera:MotionPhotoPresentationTimestampUs="0">
               <Container:Directory>
                <rdf:Seq>
                 <rdf:li rdf:parseType="Resource">
                  <Container:Item
                    Item:Mime="image/jpeg"
                    Item:Semantic="Primary"
                    Item:Length="0"
                    Item:Padding="0"/>
                 </rdf:li>
                 <rdf:li rdf:parseType="Resource">
                  <Container:Item
                    Item:Mime="video/mp4"
                    Item:Semantic="MotionPhoto"
                    Item:Length="$videoLength"/>
                 </rdf:li>
                </rdf:Seq>
               </Container:Directory>
              </rdf:Description>
             </rdf:RDF>
            </x:xmpmeta>
        """.trimIndent()

        val xmpHeader = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(StandardCharsets.US_ASCII)
        val xmpBody = xmpXml.toByteArray(StandardCharsets.UTF_8)
        val segmentPayloadSize = xmpHeader.size + xmpBody.size + 2

        FileOutputStream(destMotionJpg).use { out ->
            out.write(cleanJpeg, 0, 2)
            out.write(0xFF)
            out.write(0xE1)
            out.write((segmentPayloadSize shr 8) and 0xFF)
            out.write(segmentPayloadSize and 0xFF)
            out.write(xmpHeader)
            out.write(xmpBody)
            out.write(cleanJpeg, 2, cleanJpeg.size - 2)
            FileInputStream(motionVideoFile).use { videoIn ->
                videoIn.copyTo(out, BUFFER_SIZE)
            }
            out.flush()
        }
    }

    private fun extractAudioTrackToM4a(sourceMp4: File, destM4a: File) {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            extractor.setDataSource(sourceMp4.absolutePath)
            var audioTrackIndex = -1
            var audioFormat: AndroidMediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(AndroidMediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    audioFormat = format
                    break
                }
            }

            if (audioTrackIndex == -1 || audioFormat == null) {
                throw IllegalStateException("Video ini tidak memiliki trek audio untuk diekstrak.")
            }

            extractor.selectTrack(audioTrackIndex)
            muxer = MediaMuxer(destM4a.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val muxerTrackIndex = muxer.addTrack(audioFormat)
            muxer.start()

            val maxInputSize = runCatching {
                audioFormat.getInteger(AndroidMediaFormat.KEY_MAX_INPUT_SIZE)
            }.getOrDefault(256 * 1024).coerceAtLeast(64 * 1024)

            val buffer = ByteBuffer.allocate(maxInputSize)
            val bufferInfo = MediaCodec.BufferInfo()

            while (true) {
                val sampleSize = extractor.readSampleData(buffer, 0)
                if (sampleSize < 0) break
                bufferInfo.offset = 0
                bufferInfo.size = sampleSize
                bufferInfo.presentationTimeUs = extractor.sampleTime
                bufferInfo.flags = extractor.sampleFlags
                muxer.writeSampleData(muxerTrackIndex, buffer, bufferInfo)
                extractor.advance()
            }
            muxer.stop()
        } finally {
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun saveToMediaStore(
        sourceFile: File,
        displayName: String,
        mimeType: String,
        kind: MediaStoreKind
    ): Uri {
        val resolver = context.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = when (kind) {
                MediaStoreKind.AUDIO -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                MediaStoreKind.IMAGE -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                MediaStoreKind.VIDEO -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            }
            val relativeDir = when (kind) {
                MediaStoreKind.AUDIO -> "${Environment.DIRECTORY_MUSIC}/ClipFetch"
                MediaStoreKind.IMAGE -> "${Environment.DIRECTORY_PICTURES}/ClipFetch"
                MediaStoreKind.VIDEO -> "${Environment.DIRECTORY_MOVIES}/ClipFetch"
            }

            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativeDir)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }

            val uri = resolver.insert(collection, values)
                ?: throw IllegalStateException("Gagal membuat entri MediaStore di penyimpanan perangkat.")

            try {
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(sourceFile).use { input ->
                        input.copyTo(out, BUFFER_SIZE)
                    }
                } ?: throw IllegalStateException("Gagal membuka stream penyimpanan.")

                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                return uri
            } catch (t: Throwable) {
                resolver.delete(uri, null, null)
                throw t
            }
        } else {
            val baseDir = Environment.getExternalStoragePublicDirectory(
                when (kind) {
                    MediaStoreKind.AUDIO -> Environment.DIRECTORY_MUSIC
                    MediaStoreKind.IMAGE -> Environment.DIRECTORY_PICTURES
                    MediaStoreKind.VIDEO -> Environment.DIRECTORY_MOVIES
                }
            )
            val appDir = File(baseDir, "ClipFetch").apply { mkdirs() }
            val targetFile = File(appDir, displayName)
            FileInputStream(sourceFile).use { input ->
                FileOutputStream(targetFile).use { output ->
                    input.copyTo(output, BUFFER_SIZE)
                }
            }
            MediaScannerConnection.scanFile(context, arrayOf(targetFile.absolutePath), arrayOf(mimeType), null)
            return Uri.fromFile(targetFile)
        }
    }
}
