package com.example.data.network

import com.example.data.model.MediaFormat
import com.example.data.model.QualityOption
import com.example.data.model.ResolvedMedia
import com.example.data.model.SocialPlatform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

class MediaResolver(
    private val client: OkHttpClient = defaultOkHttpClient()
) {
    companion object {
        private const val MOBILE_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
        private const val DESKTOP_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

        fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        private val URL_PATTERN = Pattern.compile(
            "(https?://[\\w\\-._~:/?#\\[\\]@!$&'()*+,;=%]+)",
            Pattern.CASE_INSENSITIVE
        )

        fun extractFirstUrl(rawText: String): String? {
            val matcher = URL_PATTERN.matcher(rawText.trim())
            return if (matcher.find()) matcher.group(1)?.trimEnd('.', ',', ')', '"', '\'') else null
        }

        private val ADULT_VIDEO_HOSTS = setOf(
            "pornhub.com", "xvideos.com", "xnxx.com", "xhamster.com",
            "redtube.com", "youporn.com", "spankbang.com", "tube8.com",
            "eporner.com", "hclips.com", "motherless.com", "porntrex.com",
            "beeg.com", "rule34video.com"
        )

        private fun isAdultVideoHost(url: String): Boolean {
            val host = runCatching { java.net.URI(url).host?.lowercase()?.removePrefix("www.") }.getOrNull()
                ?: return false
            return ADULT_VIDEO_HOSTS.any { host == it || host.endsWith(".$it") }
        }

        fun detectPlatform(url: String): SocialPlatform {
            val lower = url.lowercase()
            return when {
                isAdultVideoHost(url) -> SocialPlatform.ADULT_VIDEO
                lower.contains("tiktok.com") -> SocialPlatform.TIKTOK
                lower.contains("instagram.com") || lower.contains("instagr.am") -> SocialPlatform.INSTAGRAM
                lower.contains("pinterest.") || lower.contains("pin.it") -> SocialPlatform.PINTEREST
                lower.contains("bilibili.tv") || lower.contains("bilibili.com") ||
                    lower.contains("b23.tv") || lower.contains("bili.im") -> SocialPlatform.BSTATION
                lower.contains("twitter.com") || lower.contains("x.com") || lower.contains("t.co/") -> SocialPlatform.X_TWITTER
                lower.contains("reddit.com") || lower.contains("redd.it") -> SocialPlatform.REDDIT
                lower.contains("facebook.com") || lower.contains("fb.watch") || lower.contains("fb.com") -> SocialPlatform.FACEBOOK
                lower.contains("youtube.com") || lower.contains("youtu.be") -> SocialPlatform.YOUTUBE
                lower.matches(Regex(".*\\.(mp4|mov|webm|mp3|m4a|aac|jpg|jpeg|png|webp|gif)(\\?.*)?$")) ->
                    SocialPlatform.DIRECT_MEDIA
                else -> SocialPlatform.UNKNOWN
            }
        }
    }

    suspend fun resolve(rawInput: String, customCobaltUrl: String = ""): Result<ResolvedMedia> =
        withContext(Dispatchers.IO) {
            runCatching {
                val extractedUrl = extractFirstUrl(rawInput)
                    ?: throw IllegalArgumentException("Tautan tidak valid. Tempel URL video, gambar, atau audio yang diawali https://")

                val expandedUrl = expandRedirectIfNeeded(extractedUrl)
                val platform = detectPlatform(expandedUrl)

                if (customCobaltUrl.isNotBlank() &&
                    platform in setOf(
                        SocialPlatform.YOUTUBE,
                        SocialPlatform.FACEBOOK,
                        SocialPlatform.INSTAGRAM,
                        SocialPlatform.TIKTOK,
                        SocialPlatform.PINTEREST,
                        SocialPlatform.BSTATION,
                        SocialPlatform.X_TWITTER,
                        SocialPlatform.ADULT_VIDEO,
                        SocialPlatform.UNKNOWN
                    )
                ) {
                    val cobaltResult = runCatching {
                        resolveViaCobalt(expandedUrl, platform, customCobaltUrl)
                    }.getOrNull()
                    // Adult-site endpoints sometimes return only a poster/image picker.
                    // Keep looking for a real video stream instead of treating that as success.
                    if (cobaltResult != null &&
                        (platform != SocialPlatform.ADULT_VIDEO || cobaltResult.videoOptions.isNotEmpty())
                    ) return@runCatching cobaltResult
                }

                when (platform) {
                    SocialPlatform.TIKTOK -> resolveTikTok(expandedUrl)
                    SocialPlatform.INSTAGRAM -> resolveInstagram(expandedUrl)
                    SocialPlatform.PINTEREST -> resolvePinterest(expandedUrl)
                    SocialPlatform.BSTATION -> resolveBstation(expandedUrl)
                    SocialPlatform.X_TWITTER -> resolveTwitter(expandedUrl)
                    SocialPlatform.REDDIT -> resolveReddit(expandedUrl)
                    SocialPlatform.DIRECT_MEDIA -> resolveDirectMedia(expandedUrl)
                    SocialPlatform.ADULT_VIDEO -> resolveAdultVideo(expandedUrl)
                    SocialPlatform.FACEBOOK, SocialPlatform.YOUTUBE, SocialPlatform.UNKNOWN ->
                        resolveGenericOrOpenGraph(expandedUrl, platform)
                }
            }
        }

    private fun expandRedirectIfNeeded(url: String): String {
        val lower = url.lowercase()
        val needsExpand = lower.contains("vm.tiktok.com") ||
            lower.contains("vt.tiktok.com") ||
            lower.contains("pin.it") ||
            lower.contains("b23.tv") ||
            lower.contains("bili.im") ||
            lower.contains("t.co/") ||
            lower.contains("redd.it") ||
            lower.contains("fb.watch") ||
            lower.contains("instagr.am")
        if (!needsExpand) return url

        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", DESKTOP_USER_AGENT)
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                resp.request.url.toString()
            }
        }.getOrDefault(url)
    }

    private fun resolvePinterest(url: String): ResolvedMedia {
        val pinId = Regex("/pin/(?:[^/]+--)?(\\d+)").find(url)?.groupValues?.getOrNull(1)
            ?: Regex("pin_id=(\\d+)").find(url)?.groupValues?.getOrNull(1)

        val videoCandidates = mutableListOf<Triple<Int, String, String>>() // height, label, url
        val imageCandidates = mutableListOf<String>()
        var title = "Pin Pinterest"
        var authorName = "Kreator Pinterest"
        var authorHandle: String? = null
        var durationSeconds: Int? = null
        var posterThumb: String? = null

        // Strategy 1: Pinterest PinResource JSON API (accurate video_list & Idea Pin slides)
        if (!pinId.isNullOrBlank()) {
            runCatching {
                val optionsJson = JSONObject().apply {
                    put("options", JSONObject().apply {
                        put("id", pinId)
                        put("field_set_key", "unauth_react_main_pin")
                    })
                }
                val apiUrl = "https://www.pinterest.com/resource/PinResource/get/?source_url=" +
                    URLEncoder.encode("/pin/$pinId/", "UTF-8") +
                    "&data=" + URLEncoder.encode(optionsJson.toString(), "UTF-8")

                val apiReq = Request.Builder()
                    .url(apiUrl)
                    .header("User-Agent", DESKTOP_USER_AGENT)
                    .header("Accept", "application/json, text/javascript, */*; q=0.01")
                    .header("X-Requested-With", "XMLHttpRequest")
                    .header("Referer", "https://www.pinterest.com/pin/$pinId/")
                    .get()
                    .build()

                val apiBody = client.newCall(apiReq).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string().orEmpty() else ""
                }

                if (apiBody.isNotBlank()) {
                    val dataObj = JSONObject(apiBody)
                        .optJSONObject("resource_response")
                        ?.optJSONObject("data")

                    if (dataObj != null) {
                        title = dataObj.optString("title", "")
                            .ifBlank { dataObj.optString("grid_title", "") }
                            .ifBlank { dataObj.optString("description", "") }
                            .ifBlank { "Pin Pinterest #$pinId" }

                        val pinner = dataObj.optJSONObject("pinner")
                        if (pinner != null) {
                            authorName = pinner.optString("full_name", "")
                                .ifBlank { pinner.optString("username", "Kreator Pinterest") }
                            pinner.optString("username", "").takeIf { it.isNotBlank() }?.let {
                                authorHandle = "@$it"
                            }
                        }

                        // Direct Pin Videos
                        extractPinterestVideoList(
                            videoList = dataObj.optJSONObject("videos")?.optJSONObject("video_list"),
                            outVideos = videoCandidates,
                            outThumb = { if (posterThumb == null) posterThumb = it },
                            outDuration = { if (durationSeconds == null) durationSeconds = it }
                        )

                        // Idea Pin / Story Pin Multi-Page Videos & Images
                        val storyPages = dataObj.optJSONObject("story_pin_data")?.optJSONArray("pages")
                        if (storyPages != null) {
                            for (p in 0 until storyPages.length()) {
                                val blocks = storyPages.optJSONObject(p)?.optJSONArray("blocks") ?: continue
                                for (b in 0 until blocks.length()) {
                                    val block = blocks.optJSONObject(b) ?: continue
                                    extractPinterestVideoList(
                                        videoList = block.optJSONObject("video")?.optJSONObject("video_list"),
                                        outVideos = videoCandidates,
                                        outThumb = { if (posterThumb == null) posterThumb = it },
                                        outDuration = { if (durationSeconds == null) durationSeconds = it }
                                    )
                                    val blockImg = block.optJSONObject("image")
                                        ?.optJSONObject("images")
                                        ?.let { imgs ->
                                            imgs.optJSONObject("originals")?.optString("url", "")
                                                ?.ifBlank { imgs.optJSONObject("736x")?.optString("url", "") }
                                        }
                                    if (!blockImg.isNullOrBlank() && blockImg.startsWith("http")) {
                                        imageCandidates.add(blockImg)
                                    }
                                }
                            }
                        }

                        // Standard Original Image
                        val imagesObj = dataObj.optJSONObject("images")
                        val origUrl = imagesObj?.optJSONObject("orig")?.optString("url", "")
                            ?.ifBlank { imagesObj.optJSONObject("736x")?.optString("url", "") }
                        if (!origUrl.isNullOrBlank() && origUrl.startsWith("http")) {
                            imageCandidates.add(origUrl)
                            if (posterThumb == null) posterThumb = origUrl
                        }
                    }
                }
            }
        }

        // Strategy 2: HTML / __PWS_DATA__ & direct pinimg video URL extraction fallback
        if (videoCandidates.isEmpty() || imageCandidates.isEmpty()) {
            val targetPage = if (!pinId.isNullOrBlank()) "https://www.pinterest.com/pin/$pinId/" else url
            val html = runCatching { fetchText(targetPage, DESKTOP_USER_AGENT) }.getOrDefault("")
            if (html.isNotBlank()) {
                if (title == "Pin Pinterest") {
                    title = extractMetaContent(html, "og:title")?.let(::unescapeHtml) ?: title
                }
                val ogImage = extractMetaContent(html, "og:image")?.let(::unescapeHtml)
                if (posterThumb == null && !ogImage.isNullOrBlank()) {
                    posterThumb = ogImage
                }

                // Scan for direct MP4 URLs on v*.pinimg.com
                val mp4Regex = Regex("https?:\\\\?/\\\\?/v[0-9]*\\.pinimg\\.com\\\\?/videos\\\\?/[^\"'\\s<>]+\\.mp4")
                mp4Regex.findAll(html).forEach { match ->
                    val cleanMp4 = unescapeJsonUrl(match.value)
                    val height = guessHeightFromPinterestUrl(cleanMp4)
                    val label = when {
                        height >= 1080 -> "1080p Full HD"
                        height >= 720 -> "720p HD"
                        height >= 480 -> "480p SD"
                        else -> "360p Hemat"
                    }
                    videoCandidates.add(Triple(height, label, cleanMp4))
                }

                // Scan og:video if present
                extractMetaContent(html, "og:video:secure_url")
                    ?: extractMetaContent(html, "og:video")?.let { ogVid ->
                        val clean = unescapeHtml(ogVid)
                        if (clean.contains(".mp4")) {
                            videoCandidates.add(Triple(720, "720p HD", clean))
                        }
                    }

                // High-res original pinimg images
                val origImgRegex = Regex("https?:\\\\?/\\\\?/i\\.pinimg\\.com\\\\?/originals\\\\?/[^\"'\\s<>]+\\.(?:jpg|jpeg|png|webp|gif)")
                origImgRegex.findAll(html).forEach { match ->
                    imageCandidates.add(unescapeJsonUrl(match.value))
                }
                if (imageCandidates.isEmpty() && !ogImage.isNullOrBlank()) {
                    imageCandidates.add(ogImage)
                }
            }
        }

        val uniqueVideos = videoCandidates
            .sortedByDescending { it.first }
            .distinctBy { it.third }
            .distinctBy { it.second }

        val uniqueImages = imageCandidates.distinct()

        if (uniqueVideos.isEmpty() && uniqueImages.isEmpty()) {
            throw IllegalStateException("Konten Pinterest tidak ditemukan atau bersifat privat.")
        }

        val videoOptions = uniqueVideos.mapIndexed { idx, (height, label, vUrl) ->
            QualityOption(
                id = "pin_vid_$idx",
                format = MediaFormat.MP4,
                label = label,
                subLabel = "MP4 • Tanpa Watermark",
                resolutionOrBitrate = "${height}p",
                downloadUrl = vUrl,
                fileExtension = "mp4",
                isNoWatermark = true,
                isRecommended = idx == 0
            )
        }

        val audioOptions = if (videoOptions.isNotEmpty()) {
            listOf(
                QualityOption(
                    id = "pin_audio_192",
                    format = MediaFormat.MP3,
                    label = "192 kbps Audio HQ",
                    subLabel = "M4A • Ekstrak Audio Video Pin",
                    resolutionOrBitrate = "192k",
                    downloadUrl = videoOptions.first().downloadUrl,
                    fileExtension = "m4a",
                    isNoWatermark = true,
                    requiresAudioExtraction = true,
                    isRecommended = true
                )
            )
        } else emptyList()

        val imageOptions = uniqueImages.mapIndexed { idx, imgUrl ->
            val ext = guessImageExtension(imgUrl)
            QualityOption(
                id = "pin_img_$idx",
                format = MediaFormat.IMAGE,
                label = when {
                    videoOptions.isNotEmpty() && idx == 0 -> "Sampul / Poster Pin (HD)"
                    uniqueImages.size > 1 -> "Foto Slide ${idx + 1} (Asli)"
                    else -> "Gambar Asli (${ext.uppercase()})"
                },
                subLabel = "${ext.uppercase()} • Resolusi Penuh Tanpa Watermark",
                resolutionOrBitrate = "Pin${idx + 1}",
                downloadUrl = imgUrl,
                fileExtension = ext,
                isNoWatermark = true,
                previewUrl = imgUrl,
                isRecommended = idx == 0
            )
        }

        val livePhotoOptions = mutableListOf<QualityOption>()
        val bestVideo = videoOptions.firstOrNull()?.downloadUrl
        val stillImg = posterThumb ?: uniqueImages.firstOrNull()
        if (bestVideo != null && stillImg != null) {
            livePhotoOptions += QualityOption(
                id = "pin_live_motion_jpg",
                format = MediaFormat.LIVE_PHOTO,
                label = "Foto Live Android (Motion JPG)",
                subLabel = "JPG + MP4 • Tahan di Galeri/Google Photos",
                resolutionOrBitrate = "LiveJPG",
                downloadUrl = bestVideo,
                fileExtension = "jpg",
                isNoWatermark = true,
                stillImageUrlForLivePhoto = stillImg,
                previewUrl = stillImg,
                isRecommended = true
            )
            livePhotoOptions += QualityOption(
                id = "pin_live_clip_mp4",
                format = MediaFormat.LIVE_PHOTO,
                label = "Klip Foto Live (MP4)",
                subLabel = "MP4 • Klip Gerak Tanpa Watermark",
                resolutionOrBitrate = "LiveMP4",
                downloadUrl = bestVideo,
                fileExtension = "mp4",
                isNoWatermark = true,
                previewUrl = stillImg
            )
        } else {
            uniqueImages.firstOrNull { guessImageExtension(it) == "gif" }?.let { gifUrl ->
                livePhotoOptions += QualityOption(
                    id = "pin_live_gif",
                    format = MediaFormat.LIVE_PHOTO,
                    label = "GIF Animasi Asli",
                    subLabel = "GIF • Animasi Bergerak",
                    resolutionOrBitrate = "GIF",
                    downloadUrl = gifUrl,
                    fileExtension = "gif",
                    isNoWatermark = true,
                    previewUrl = gifUrl,
                    isRecommended = true
                )
            }
        }

        return ResolvedMedia(
            originalUrl = url,
            platform = SocialPlatform.PINTEREST,
            title = title.take(120),
            authorName = authorName,
            authorHandle = authorHandle,
            thumbnailUrl = stillImg,
            durationSeconds = durationSeconds,
            videoOptions = videoOptions,
            audioOptions = audioOptions,
            imageOptions = imageOptions,
            livePhotoOptions = livePhotoOptions,
            isNoWatermarkVerified = true,
            sourceEngine = "Pinterest Video & Media Parser"
        )
    }

    private fun extractPinterestVideoList(
        videoList: JSONObject?,
        outVideos: MutableList<Triple<Int, String, String>>,
        outThumb: (String) -> Unit,
        outDuration: (Int) -> Unit
    ) {
        if (videoList == null) return
        val keys = videoList.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val entry = videoList.optJSONObject(key) ?: continue
            val vUrl = entry.optString("url", "")
            val thumb = entry.optString("thumbnail", "")
            if (thumb.startsWith("http")) outThumb(thumb)
            val durMs = entry.optInt("duration", 0)
            if (durMs > 0) outDuration((durMs / 1000).coerceAtLeast(1))

            if (vUrl.startsWith("http") && (vUrl.contains(".mp4") || !vUrl.contains(".m3u8"))) {
                val h = entry.optInt("height", 0)
                val w = entry.optInt("width", 0)
                val minDim = if (h > 0 && w > 0) minOf(h, w) else guessHeightFromPinterestUrl(vUrl)
                val height = when {
                    key.contains("1080") || minDim >= 1000 -> 1080
                    key.contains("720") || minDim >= 700 -> 720
                    key.contains("480") || minDim >= 450 -> 480
                    minDim > 0 -> minDim
                    else -> 720
                }
                val label = when {
                    height >= 1080 -> "1080p Full HD"
                    height >= 720 -> "720p HD"
                    height >= 480 -> "480p SD"
                    else -> "${height}p Hemat"
                }
                outVideos.add(Triple(height, label, vUrl))
            }
        }
    }

    private fun guessHeightFromPinterestUrl(url: String): Int {
        val lower = url.lowercase()
        return when {
            lower.contains("1080p") -> 1080
            lower.contains("720p") || lower.contains("/mc/720p/") -> 720
            lower.contains("480p") -> 480
            lower.contains("expmp4") -> 720
            else -> 480
        }
    }

    private fun resolveBstation(url: String): ResolvedMedia {
        val lower = url.lowercase()
        return if (lower.contains("bilibili.com")) {
            resolveBilibiliMain(url)
        } else {
            resolveBstationGlobal(url)
        }
    }

    private fun resolveBstationGlobal(url: String): ResolvedMedia {
        val bstationHeaders = mapOf(
            "User-Agent" to DESKTOP_USER_AGENT,
            "Referer" to "https://www.bilibili.tv/",
            "Origin" to "https://www.bilibili.tv"
        )

        val aidMatch = Regex("/video/(\\d+)").find(url)?.groupValues?.getOrNull(1)
        val epMatch = Regex("/play/\\d+/(\\d+)").find(url)?.groupValues?.getOrNull(1)
        val seasonMatch = Regex("/play/(\\d+)").find(url)?.groupValues?.getOrNull(1)

        // Fetch page metadata for title, cover, author
        val pageHtml = runCatching { fetchText(url, DESKTOP_USER_AGENT) }.getOrDefault("")
        var title = extractMetaContent(pageHtml, "og:title")?.let(::unescapeHtml)
            ?.replace(Regex("\\s*-\\s*Bstation.*$", RegexOption.IGNORE_CASE), "")
            ?.ifBlank { null }
            ?: "Video Bstation"
        var thumb = extractMetaContent(pageHtml, "og:image")?.let(::unescapeHtml)
        var authorName = "Kreator Bstation"

        val videoOptions = mutableListOf<QualityOption>()
        val audioOptions = mutableListOf<QualityOption>()

        // Try Bstation UGC / OGV playurl API
        val playApiUrl = when {
            !aidMatch.isNullOrBlank() ->
                "https://api.bilibili.tv/intl/gateway/web/playurl?s_locale=id_ID&platform=web&aid=$aidMatch&qn=64&type=0&device=wap&tf=0"
            !epMatch.isNullOrBlank() ->
                "https://api.bilibili.tv/intl/gateway/web/playurl?s_locale=id_ID&platform=web&ep_id=$epMatch&qn=64&type=0&device=wap&tf=0"
            else -> null
        }

        if (playApiUrl != null) {
            val apiJson = runCatching {
                fetchTextWithHeaders(playApiUrl, bstationHeaders)
            }.getOrDefault("")

            if (apiJson.isNotBlank()) {
                val root = JSONObject(apiJson)
                if (root.optInt("code", -1) == 0) {
                    val playurl = root.optJSONObject("data")?.optJSONObject("playurl")
                    if (playurl != null) {
                        val durMs = playurl.optInt("duration", 0)
                        val audioArr = playurl.optJSONArray("audio_resource")
                        var bestAudioUrl: String? = null
                        var bestAudioSize: Long? = null
                        if (audioArr != null && audioArr.length() > 0) {
                            var maxAudioQ = -1
                            for (i in 0 until audioArr.length()) {
                                val aObj = audioArr.getJSONObject(i)
                                val q = aObj.optInt("quality", 0)
                                val aUrl = aObj.optString("url", "")
                                    .ifBlank { aObj.optJSONArray("backup_url")?.optString(0, "").orEmpty() }
                                if (aUrl.startsWith("http") && q >= maxAudioQ) {
                                    maxAudioQ = q
                                    bestAudioUrl = aUrl
                                    bestAudioSize = aObj.optLong("size", 0L).takeIf { it > 0 }
                                }
                            }
                        }

                        if (!bestAudioUrl.isNullOrBlank()) {
                            audioOptions += QualityOption(
                                id = "bst_audio_hq",
                                format = MediaFormat.MP3,
                                label = "192 kbps Audio Asli",
                                subLabel = "M4A • Audio Bstation Tanpa Watermark",
                                resolutionOrBitrate = "192k",
                                downloadUrl = bestAudioUrl,
                                fileExtension = "m4a",
                                estimatedSizeBytes = bestAudioSize,
                                isNoWatermark = true,
                                requestHeaders = bstationHeaders,
                                isRecommended = true
                            )
                        }

                        val videoArr = playurl.optJSONArray("video")
                        if (videoArr != null) {
                            val parsedStreams = mutableListOf<Triple<Int, String, QualityOption>>()
                            for (i in 0 until videoArr.length()) {
                                val vItem = videoArr.getJSONObject(i)
                                val streamInfo = vItem.optJSONObject("stream_info")
                                val vRes = vItem.optJSONObject("video_resource") ?: continue
                                val vUrl = vRes.optString("url", "")
                                    .ifBlank { vRes.optJSONArray("backup_url")?.optString(0, "").orEmpty() }
                                if (!vUrl.startsWith("http")) continue

                                val qn = streamInfo?.optInt("quality", 0) ?: 0
                                val desc = streamInfo?.optString("desc_words", "").orEmpty()
                                val vSize = vRes.optLong("size", 0L).takeIf { it > 0 }
                                val totalSize = if (vSize != null && bestAudioSize != null) vSize + bestAudioSize else vSize

                                val label = when {
                                    desc.contains("1080") || qn >= 80 -> "1080p Full HD"
                                    desc.contains("720") || qn >= 64 -> "720p HD"
                                    desc.contains("480") || qn >= 32 -> "480p SD"
                                    desc.contains("360") || qn >= 16 -> "360p Hemat"
                                    desc.isNotBlank() -> desc
                                    else -> "HD"
                                }
                                val resTag = label.substringBefore(" ")
                                parsedStreams.add(
                                    Triple(
                                        qn,
                                        label,
                                        QualityOption(
                                            id = "bst_vid_$i",
                                            format = MediaFormat.MP4,
                                            label = label,
                                            subLabel = "MP4 • Tanpa Watermark",
                                            resolutionOrBitrate = resTag,
                                            downloadUrl = vUrl,
                                            fileExtension = "mp4",
                                            estimatedSizeBytes = totalSize,
                                            isNoWatermark = true,
                                            separateAudioUrlForMuxing = bestAudioUrl,
                                            requestHeaders = bstationHeaders,
                                            isRecommended = false
                                        )
                                    )
                                )
                            }

                            val sorted = parsedStreams
                                .sortedByDescending { it.first }
                                .distinctBy { it.second }
                            sorted.forEachIndexed { idx, (_, _, opt) ->
                                videoOptions += opt.copy(isRecommended = idx == 0)
                            }
                        }

                        if (durMs > 0 && videoOptions.isNotEmpty() && audioOptions.isEmpty()) {
                            audioOptions += QualityOption(
                                id = "bst_audio_extract",
                                format = MediaFormat.MP3,
                                label = "192 kbps Audio HQ",
                                subLabel = "M4A • Ekstrak Audio Bstation",
                                resolutionOrBitrate = "192k",
                                downloadUrl = videoOptions.first().downloadUrl,
                                fileExtension = "m4a",
                                isNoWatermark = true,
                                requiresAudioExtraction = true,
                                requestHeaders = bstationHeaders,
                                isRecommended = true
                            )
                        }
                    }
                }
            }
        }

        // Also scan HTML for any embedded playurl / mp4 fallback if API yielded nothing
        if (videoOptions.isEmpty() && pageHtml.isNotBlank()) {
            val mp4Match = Regex("https?:\\\\?/\\\\?/[^\"'\\s<>]+\\.mp4[^\"'\\s<>]*").find(pageHtml)
            if (mp4Match != null) {
                val directMp4 = unescapeJsonUrl(mp4Match.value)
                videoOptions += QualityOption(
                    id = "bst_html_mp4",
                    format = MediaFormat.MP4,
                    label = "720p HD",
                    subLabel = "MP4 • Tanpa Watermark",
                    resolutionOrBitrate = "720p",
                    downloadUrl = directMp4,
                    fileExtension = "mp4",
                    isNoWatermark = true,
                    requestHeaders = bstationHeaders,
                    isRecommended = true
                )
                audioOptions += QualityOption(
                    id = "bst_html_audio",
                    format = MediaFormat.MP3,
                    label = "192 kbps Audio HQ",
                    subLabel = "M4A • Ekstrak Audio",
                    resolutionOrBitrate = "192k",
                    downloadUrl = directMp4,
                    fileExtension = "m4a",
                    isNoWatermark = true,
                    requiresAudioExtraction = true,
                    requestHeaders = bstationHeaders,
                    isRecommended = true
                )
            }
        }

        if (videoOptions.isEmpty()) {
            val detailHint = if (seasonMatch != null) {
                "Episode anime Bstation ini terkunci VIP/DRM wilayah. Untuk video kreator Bstation publik bisa langsung diunduh, atau gunakan server Cobalt di Setelan."
            } else {
                "Video Bstation ini bersifat privat/terkunci wilayah atau memerlukan server Cobalt di Setelan."
            }
            throw IllegalStateException(detailHint)
        }

        val imageOptions = if (!thumb.isNullOrBlank()) {
            listOf(
                QualityOption(
                    id = "bst_cover",
                    format = MediaFormat.IMAGE,
                    label = "Sampul Video (HD)",
                    subLabel = "JPG • Thumbnail Resolusi Asli",
                    resolutionOrBitrate = "Cover",
                    downloadUrl = thumb,
                    fileExtension = guessImageExtension(thumb),
                    isNoWatermark = true,
                    previewUrl = thumb,
                    isRecommended = true
                )
            )
        } else emptyList()

        return ResolvedMedia(
            originalUrl = url,
            platform = SocialPlatform.BSTATION,
            title = title.take(120),
            authorName = authorName,
            thumbnailUrl = thumb,
            videoOptions = videoOptions,
            audioOptions = audioOptions,
            imageOptions = imageOptions,
            isNoWatermarkVerified = true,
            sourceEngine = "Bstation Direct No-WM"
        )
    }

    private fun resolveBilibiliMain(url: String): ResolvedMedia {
        val biliHeaders = mapOf(
            "User-Agent" to DESKTOP_USER_AGENT,
            "Referer" to "https://www.bilibili.com/"
        )

        val bvid = Regex("(BV[0-9A-Za-z]+)").find(url)?.groupValues?.getOrNull(1)
        val aid = Regex("/video/av(\\d+)").find(url)?.groupValues?.getOrNull(1)
        if (bvid == null && aid == null) {
            throw IllegalArgumentException("Format tautan Bilibili tidak dikenali. Gunakan tautan /video/BV...")
        }

        val viewParam = if (bvid != null) "bvid=$bvid" else "aid=$aid"
        val viewJson = fetchTextWithHeaders("https://api.bilibili.com/x/web-interface/view?$viewParam", biliHeaders)
        val viewRoot = JSONObject(viewJson)
        if (viewRoot.optInt("code", -1) != 0) {
            throw IllegalStateException("Video Bilibili tidak ditemukan atau memerlukan login.")
        }

        val data = viewRoot.getJSONObject("data")
        val title = data.optString("title", "Video Bilibili")
        val thumb = data.optString("pic", "").replace("http://", "https://").takeIf { it.isNotBlank() }
        val duration = data.optInt("duration", 0).takeIf { it > 0 }
        val author = data.optJSONObject("owner")?.optString("name", "Kreator Bilibili") ?: "Kreator Bilibili"
        val cid = data.optLong("cid", 0L)
        val resolvedBvid = data.optString("bvid", bvid ?: "")

        val videoOptions = mutableListOf<QualityOption>()
        val audioOptions = mutableListOf<QualityOption>()

        // 1) Try DASH streams (1080p, 720p, 480p) + Audio track
        runCatching {
            val dashJson = fetchTextWithHeaders(
                "https://api.bilibili.com/x/player/playurl?bvid=$resolvedBvid&cid=$cid&qn=80&fnval=16&fourk=1",
                biliHeaders
            )
            val dashRoot = JSONObject(dashJson)
            if (dashRoot.optInt("code", -1) == 0) {
                val dash = dashRoot.optJSONObject("data")?.optJSONObject("dash")
                val dashAudioArr = dash?.optJSONArray("audio")
                val bestAudioUrl = dashAudioArr?.optJSONObject(0)?.let { a ->
                    a.optString("baseUrl", "").ifBlank { a.optString("base_url", "") }
                }?.takeIf { it.startsWith("http") }

                if (!bestAudioUrl.isNullOrBlank()) {
                    audioOptions += QualityOption(
                        id = "bili_audio_dash",
                        format = MediaFormat.MP3,
                        label = "192 kbps Audio Asli",
                        subLabel = "M4A • Audio Bilibili Tanpa Watermark",
                        resolutionOrBitrate = "192k",
                        downloadUrl = bestAudioUrl,
                        fileExtension = "m4a",
                        isNoWatermark = true,
                        requestHeaders = biliHeaders,
                        isRecommended = true
                    )
                }

                val dashVideoArr = dash?.optJSONArray("video")
                if (dashVideoArr != null) {
                    val candidates = mutableListOf<Triple<Int, String, QualityOption>>()
                    for (i in 0 until dashVideoArr.length()) {
                        val vObj = dashVideoArr.getJSONObject(i)
                        val codecId = vObj.optInt("codecid", 7)
                        val idQn = vObj.optInt("id", 0)
                        val vUrl = vObj.optString("baseUrl", "").ifBlank { vObj.optString("base_url", "") }
                        if (!vUrl.startsWith("http")) continue
                        val height = vObj.optInt("height", 0)
                        val label = when {
                            height >= 1080 || idQn >= 80 -> "1080p Full HD"
                            height >= 720 || idQn >= 64 -> "720p HD"
                            height >= 480 || idQn >= 32 -> "480p SD"
                            else -> "360p Hemat"
                        }
                        // Prefer AVC (codecid == 7) over HEVC/AV1 for maximum device compatibility
                        val score = idQn * 10 + if (codecId == 7) 5 else 0
                        candidates.add(
                            Triple(
                                score,
                                label,
                                QualityOption(
                                    id = "bili_dash_$i",
                                    format = MediaFormat.MP4,
                                    label = label,
                                    subLabel = "MP4 • Tanpa Watermark",
                                    resolutionOrBitrate = label.substringBefore(" "),
                                    downloadUrl = vUrl,
                                    fileExtension = "mp4",
                                    isNoWatermark = true,
                                    separateAudioUrlForMuxing = bestAudioUrl,
                                    requestHeaders = biliHeaders
                                )
                            )
                        )
                    }
                    candidates
                        .sortedByDescending { it.first }
                        .distinctBy { it.second }
                        .forEachIndexed { idx, (_, _, opt) ->
                            videoOptions += opt.copy(isRecommended = idx == 0)
                        }
                }
            }
        }

        // 2) Single muxed MP4 fallback (platform=html5)
        if (videoOptions.isEmpty()) {
            val mp4Json = fetchTextWithHeaders(
                "https://api.bilibili.com/x/player/playurl?bvid=$resolvedBvid&cid=$cid&qn=80&fnval=0&platform=html5&high_quality=1",
                biliHeaders
            )
            val durl = JSONObject(mp4Json).optJSONObject("data")?.optJSONArray("durl")
            val mp4Url = durl?.optJSONObject(0)?.optString("url", "").orEmpty()
            if (mp4Url.startsWith("http")) {
                videoOptions += QualityOption(
                    id = "bili_mp4_single",
                    format = MediaFormat.MP4,
                    label = "720p HD",
                    subLabel = "MP4 • Tanpa Watermark",
                    resolutionOrBitrate = "720p",
                    downloadUrl = mp4Url,
                    fileExtension = "mp4",
                    isNoWatermark = true,
                    requestHeaders = biliHeaders,
                    isRecommended = true
                )
                audioOptions += QualityOption(
                    id = "bili_audio_extract",
                    format = MediaFormat.MP3,
                    label = "192 kbps Audio HQ",
                    subLabel = "M4A • Ekstrak Audio",
                    resolutionOrBitrate = "192k",
                    downloadUrl = mp4Url,
                    fileExtension = "m4a",
                    isNoWatermark = true,
                    requiresAudioExtraction = true,
                    requestHeaders = biliHeaders,
                    isRecommended = true
                )
            }
        }

        if (videoOptions.isEmpty()) {
            throw IllegalStateException("Stream video Bilibili tidak dapat diakses.")
        }

        val imageOptions = if (!thumb.isNullOrBlank()) {
            listOf(
                QualityOption(
                    id = "bili_cover",
                    format = MediaFormat.IMAGE,
                    label = "Sampul Video (HD)",
                    subLabel = "JPG • Thumbnail Resolusi Asli",
                    resolutionOrBitrate = "Cover",
                    downloadUrl = thumb,
                    fileExtension = guessImageExtension(thumb),
                    isNoWatermark = true,
                    previewUrl = thumb,
                    isRecommended = true
                )
            )
        } else emptyList()

        return ResolvedMedia(
            originalUrl = url,
            platform = SocialPlatform.BSTATION,
            title = title.take(120),
            authorName = author,
            thumbnailUrl = thumb,
            durationSeconds = duration,
            videoOptions = videoOptions,
            audioOptions = audioOptions,
            imageOptions = imageOptions,
            isNoWatermarkVerified = true,
            sourceEngine = "Bilibili Direct No-WM"
        )
    }

    private fun resolveTikTok(url: String): ResolvedMedia {
        val encoded = URLEncoder.encode(url, "UTF-8")
        val apiUrl = "https://www.tikwm.com/api/?url=$encoded&hd=1"
        val request = Request.Builder()
            .url(apiUrl)
            .header("User-Agent", MOBILE_USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()

        val bodyString = client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("Server TikTok merespons kode ${resp.code}")
            }
            resp.body?.string().orEmpty()
        }

        val root = JSONObject(bodyString)
        val code = root.optInt("code", -1)
        if (code != 0 || !root.has("data") || root.isNull("data")) {
            val msg = root.optString("msg", "").ifBlank { "Konten TikTok tidak ditemukan atau bersifat privat." }
            throw IllegalStateException(msg)
        }

        val data = root.getJSONObject("data")
        val title = data.optString("title", "").ifBlank { "Postingan TikTok" }
        val duration = data.optInt("duration", 0).takeIf { it > 0 }
        val cover = normalizeTikWmUrl(data.optString("origin_cover", "").ifBlank { data.optString("cover", "") })
        val authorObj = data.optJSONObject("author")
        val authorName = authorObj?.optString("nickname", "")?.ifBlank { null } ?: "Kreator TikTok"
        val authorHandle = authorObj?.optString("unique_id", "")?.takeIf { it.isNotBlank() }?.let { "@$it" }

        val hdPlay = normalizeTikWmUrl(data.optString("hdplay", ""))
        val sdPlay = normalizeTikWmUrl(data.optString("play", ""))
        val wmPlay = normalizeTikWmUrl(data.optString("wmplay", ""))
        val musicUrl = normalizeTikWmUrl(
            data.optString("music", "").ifBlank {
                data.optJSONObject("music_info")?.optString("play", "").orEmpty()
            }
        )
        val hdSize = data.optLong("hd_size", 0L).takeIf { it > 0 }
        val sdSize = data.optLong("size", 0L).takeIf { it > 0 }

        val rawImages = data.optJSONArray("images")
        val slideImageUrls = mutableListOf<String>()
        if (rawImages != null) {
            for (i in 0 until rawImages.length()) {
                val imgUrl = normalizeTikWmUrl(rawImages.optString(i, ""))
                if (imgUrl.startsWith("http")) {
                    slideImageUrls.add(imgUrl)
                }
            }
        }

        val videoOptions = mutableListOf<QualityOption>()
        if (hdPlay.isNotBlank()) {
            videoOptions += QualityOption(
                id = "tt_hd_nowm",
                format = MediaFormat.MP4,
                label = "1080p Full HD",
                subLabel = "MP4 • Tanpa Watermark",
                resolutionOrBitrate = "1080p",
                downloadUrl = hdPlay,
                fileExtension = "mp4",
                estimatedSizeBytes = hdSize,
                isNoWatermark = true,
                isRecommended = true
            )
        }
        if (sdPlay.isNotBlank() && sdPlay != hdPlay) {
            videoOptions += QualityOption(
                id = "tt_sd_nowm",
                format = MediaFormat.MP4,
                label = "720p HD Cepat",
                subLabel = "MP4 • Tanpa Watermark",
                resolutionOrBitrate = "720p",
                downloadUrl = sdPlay,
                fileExtension = "mp4",
                estimatedSizeBytes = sdSize,
                isNoWatermark = true,
                isRecommended = hdPlay.isBlank()
            )
        }
        if (videoOptions.isEmpty() && wmPlay.isNotBlank() && slideImageUrls.isEmpty()) {
            videoOptions += QualityOption(
                id = "tt_wm_fallback",
                format = MediaFormat.MP4,
                label = "480p Standar",
                subLabel = "MP4 • Cadangan Server",
                resolutionOrBitrate = "480p",
                downloadUrl = wmPlay,
                fileExtension = "mp4",
                estimatedSizeBytes = sdSize,
                isNoWatermark = false,
                isRecommended = true
            )
        }

        val audioOptions = mutableListOf<QualityOption>()
        if (musicUrl.isNotBlank()) {
            audioOptions += QualityOption(
                id = "tt_mp3_orig",
                format = MediaFormat.MP3,
                label = "128 kbps MP3 Asli",
                subLabel = "MP3 • Audio Musik TikTok",
                resolutionOrBitrate = "128k",
                downloadUrl = musicUrl,
                fileExtension = "mp3",
                estimatedSizeBytes = null,
                isNoWatermark = true,
                requiresAudioExtraction = false,
                isRecommended = true
            )
        }
        val extractSource = hdPlay.ifBlank { sdPlay }
        if (extractSource.isNotBlank()) {
            audioOptions += QualityOption(
                id = "tt_aac_hd",
                format = MediaFormat.MP3,
                label = "192 kbps Audio HD",
                subLabel = "M4A • Ekstrak Trek Audio HD",
                resolutionOrBitrate = "192k",
                downloadUrl = extractSource,
                fileExtension = "m4a",
                estimatedSizeBytes = null,
                isNoWatermark = true,
                requiresAudioExtraction = true,
                isRecommended = musicUrl.isBlank()
            )
        }

        val imageOptions = mutableListOf<QualityOption>()
        if (slideImageUrls.isNotEmpty()) {
            slideImageUrls.forEachIndexed { idx, imgUrl ->
                imageOptions += QualityOption(
                    id = "tt_slide_$idx",
                    format = MediaFormat.IMAGE,
                    label = "Foto Slide ${idx + 1}",
                    subLabel = "JPG • Resolusi Asli Tanpa Watermark",
                    resolutionOrBitrate = "Foto${idx + 1}",
                    downloadUrl = imgUrl,
                    fileExtension = guessImageExtension(imgUrl),
                    isNoWatermark = true,
                    previewUrl = imgUrl,
                    isRecommended = idx == 0
                )
            }
        } else if (cover.isNotBlank()) {
            imageOptions += QualityOption(
                id = "tt_cover_hd",
                format = MediaFormat.IMAGE,
                label = "Sampul / Foto HD",
                subLabel = "JPG • Gambar Resolusi Asli",
                resolutionOrBitrate = "CoverHD",
                downloadUrl = cover,
                fileExtension = guessImageExtension(cover),
                isNoWatermark = true,
                previewUrl = cover,
                isRecommended = true
            )
        }

        val livePhotoOptions = mutableListOf<QualityOption>()
        val motionUrl = hdPlay.ifBlank { sdPlay }
        val stillForLive = slideImageUrls.firstOrNull() ?: cover
        if (motionUrl.isNotBlank() && stillForLive.isNotBlank()) {
            livePhotoOptions += QualityOption(
                id = "tt_live_motion_jpg",
                format = MediaFormat.LIVE_PHOTO,
                label = "Foto Live Android (Motion JPG)",
                subLabel = "JPG + MP4 • Tahan di Galeri/Google Photos",
                resolutionOrBitrate = "LiveJPG",
                downloadUrl = motionUrl,
                fileExtension = "jpg",
                isNoWatermark = true,
                stillImageUrlForLivePhoto = stillForLive,
                previewUrl = stillForLive,
                isRecommended = true
            )
            livePhotoOptions += QualityOption(
                id = "tt_live_clip_mp4",
                format = MediaFormat.LIVE_PHOTO,
                label = "Klip Foto Live (MP4 Gerak)",
                subLabel = "MP4 • Klip Gerak Tanpa Watermark",
                resolutionOrBitrate = "LiveMP4",
                downloadUrl = motionUrl,
                fileExtension = "mp4",
                estimatedSizeBytes = hdSize ?: sdSize,
                isNoWatermark = true,
                previewUrl = stillForLive,
                isRecommended = false
            )
        }

        if (videoOptions.isEmpty() && audioOptions.isEmpty() && imageOptions.isEmpty()) {
            throw IllegalStateException("Tidak ada video, foto, atau audio yang bisa diambil dari tautan ini.")
        }

        return ResolvedMedia(
            originalUrl = url,
            platform = SocialPlatform.TIKTOK,
            title = title,
            authorName = authorName,
            authorHandle = authorHandle,
            thumbnailUrl = (cover.takeIf { it.isNotBlank() } ?: slideImageUrls.firstOrNull()),
            durationSeconds = duration,
            videoOptions = videoOptions,
            audioOptions = audioOptions,
            imageOptions = imageOptions,
            livePhotoOptions = livePhotoOptions,
            isNoWatermarkVerified = true,
            sourceEngine = "TikWM Direct HD"
        )
    }

    private fun normalizeTikWmUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return ""
        return if (trimmed.startsWith("/")) "https://www.tikwm.com$trimmed" else trimmed
    }

    private fun resolveInstagram(url: String): ResolvedMedia {
        val shortcodeRegex = Regex("/(?:reel|reels|p|tv)/([A-Za-z0-9_-]+)")
        val shortcode = shortcodeRegex.find(url)?.groupValues?.getOrNull(1)
            ?: throw IllegalArgumentException("Format tautan Instagram tidak dikenali. Gunakan tautan Reel atau Post.")

        val embedUrl = "https://www.instagram.com/p/$shortcode/embed/captioned/"
        val html = fetchText(embedUrl, DESKTOP_USER_AGENT)

        val videoUrls = mutableListOf<Pair<String, String>>()
        val jsonVideoPattern = Regex("\"video_url\"\\s*:\\s*\"([^\"]+)\"")
        jsonVideoPattern.findAll(html).forEachIndexed { idx, match ->
            val decoded = unescapeJsonUrl(match.groupValues[1])
            if (decoded.startsWith("http")) {
                val label = if (idx == 0) "1080p Full HD" else "720p HD"
                videoUrls.add(label to decoded)
            }
        }

        val imageUrls = mutableListOf<String>()
        Regex("\"display_url\"\\s*:\\s*\"([^\"]+)\"").findAll(html).forEach { match ->
            val decoded = unescapeJsonUrl(match.groupValues[1])
            if (decoded.startsWith("http")) imageUrls.add(decoded)
        }
        Regex("class=\"EmbeddedMediaImage\"[^>]*src=\"([^\"]+)\"").findAll(html).forEach { match ->
            val decoded = unescapeHtml(match.groupValues[1])
            if (decoded.startsWith("http")) imageUrls.add(decoded)
        }

        if (videoUrls.isEmpty() && imageUrls.isEmpty()) {
            val fallbackHtml = fetchText("https://www.instagram.com/p/$shortcode/", MOBILE_USER_AGENT)
            extractMetaContent(fallbackHtml, "og:video")?.let { ogVideo ->
                videoUrls.add("720p HD" to unescapeHtml(ogVideo))
            }
            jsonVideoPattern.findAll(fallbackHtml).forEach { match ->
                val decoded = unescapeJsonUrl(match.groupValues[1])
                if (decoded.startsWith("http")) {
                    videoUrls.add("1080p Full HD" to decoded)
                }
            }
            extractMetaContent(fallbackHtml, "og:image")?.let { ogImg ->
                imageUrls.add(unescapeHtml(ogImg))
            }
        } else {
            extractMetaContent(html, "og:image")?.let { ogImg ->
                imageUrls.add(unescapeHtml(ogImg))
            }
        }

        val uniqueVideos = videoUrls.distinctBy { it.second }
        val uniqueImages = imageUrls.distinct()

        if (uniqueVideos.isEmpty() && uniqueImages.isEmpty()) {
            throw IllegalStateException(
                "Konten Instagram ini privat atau dibatasi login. Coba akun publik atau atur server Cobalt di Setelan."
            )
        }

        val thumb = uniqueImages.firstOrNull()
            ?: Regex("\"thumbnail_src\"\\s*:\\s*\"([^\"]+)\"").find(html)?.groupValues?.getOrNull(1)?.let(::unescapeJsonUrl)

        val author = Regex("\"username\"\\s*:\\s*\"([^\"]+)\"").find(html)?.groupValues?.getOrNull(1)
            ?: Regex("class=\"UsernameText\"[^>]*>([^<]+)<").find(html)?.groupValues?.getOrNull(1)
            ?: "Kreator Instagram"

        val caption = Regex("class=\"Caption\"[^>]*>.*?<br\\s*/?>([^<]+)", setOf(RegexOption.DOT_MATCHES_ALL))
            .find(html)?.groupValues?.getOrNull(1)?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: "Postingan Instagram ($shortcode)"

        val videoOptions = uniqueVideos.mapIndexed { index, (resLabel, vUrl) ->
            QualityOption(
                id = "ig_vid_$index",
                format = MediaFormat.MP4,
                label = resLabel,
                subLabel = "MP4 • Tanpa Watermark",
                resolutionOrBitrate = resLabel.substringBefore(" "),
                downloadUrl = vUrl,
                fileExtension = "mp4",
                isNoWatermark = true,
                isRecommended = index == 0
            )
        }

        val audioOptions = if (uniqueVideos.isNotEmpty()) {
            listOf(
                QualityOption(
                    id = "ig_audio_192",
                    format = MediaFormat.MP3,
                    label = "192 kbps Audio HQ",
                    subLabel = "M4A • Ekstrak Audio Reel",
                    resolutionOrBitrate = "192k",
                    downloadUrl = uniqueVideos.first().second,
                    fileExtension = "m4a",
                    isNoWatermark = true,
                    requiresAudioExtraction = true,
                    isRecommended = true
                )
            )
        } else emptyList()

        val imageOptions = uniqueImages.mapIndexed { idx, imgUrl ->
            QualityOption(
                id = "ig_img_$idx",
                format = MediaFormat.IMAGE,
                label = if (uniqueImages.size > 1) "Foto Slide ${idx + 1}" else "Foto HD Asli",
                subLabel = "JPG • Tanpa Watermark",
                resolutionOrBitrate = "IG${idx + 1}",
                downloadUrl = imgUrl,
                fileExtension = guessImageExtension(imgUrl),
                isNoWatermark = true,
                previewUrl = imgUrl,
                isRecommended = idx == 0
            )
        }

        val livePhotoOptions = if (uniqueVideos.isNotEmpty() && thumb != null) {
            listOf(
                QualityOption(
                    id = "ig_live_motion_jpg",
                    format = MediaFormat.LIVE_PHOTO,
                    label = "Foto Live Android (Motion JPG)",
                    subLabel = "JPG + MP4 • Tahan di Galeri/Google Photos",
                    resolutionOrBitrate = "LiveJPG",
                    downloadUrl = uniqueVideos.first().second,
                    fileExtension = "jpg",
                    isNoWatermark = true,
                    stillImageUrlForLivePhoto = thumb,
                    previewUrl = thumb,
                    isRecommended = true
                ),
                QualityOption(
                    id = "ig_live_clip_mp4",
                    format = MediaFormat.LIVE_PHOTO,
                    label = "Klip Foto Live (MP4)",
                    subLabel = "MP4 • Klip Gerak Tanpa Watermark",
                    resolutionOrBitrate = "LiveMP4",
                    downloadUrl = uniqueVideos.first().second,
                    fileExtension = "mp4",
                    isNoWatermark = true,
                    previewUrl = thumb
                )
            )
        } else emptyList()

        return ResolvedMedia(
            originalUrl = url,
            platform = SocialPlatform.INSTAGRAM,
            title = unescapeHtml(caption).take(120),
            authorName = author.removePrefix("@"),
            authorHandle = "@${author.removePrefix("@")}",
            thumbnailUrl = thumb,
            durationSeconds = null,
            videoOptions = videoOptions,
            audioOptions = audioOptions,
            imageOptions = imageOptions,
            livePhotoOptions = livePhotoOptions,
            isNoWatermarkVerified = true,
            sourceEngine = "Instagram Direct Parser"
        )
    }

    private fun resolveTwitter(url: String): ResolvedMedia {
        val statusId = Regex("/status/(\\d+)").find(url)?.groupValues?.getOrNull(1)
            ?: throw IllegalArgumentException("Tautan X/Twitter harus berisi ID status (/status/...).")

        val apiUrl = "https://api.fxtwitter.com/status/$statusId"
        val jsonText = fetchText(apiUrl, MOBILE_USER_AGENT)
        val root = JSONObject(jsonText)
        val tweet = root.optJSONObject("tweet")
            ?: throw IllegalStateException("Postingan X tidak ditemukan.")

        val title = tweet.optString("text", "").ifBlank { "Postingan X ($statusId)" }
        val authorObj = tweet.optJSONObject("author")
        val authorName = authorObj?.optString("name", "")?.ifBlank { null } ?: "Pengguna X"
        val authorHandle = authorObj?.optString("screen_name", "")?.takeIf { it.isNotBlank() }?.let { "@$it" }

        val mediaObj = tweet.optJSONObject("media")
            ?: throw IllegalStateException("Postingan X ini tidak memiliki media.")

        val photosArray = mediaObj.optJSONArray("photos")
        val videosArray = mediaObj.optJSONArray("videos")

        val imageOptions = mutableListOf<QualityOption>()
        if (photosArray != null) {
            for (i in 0 until photosArray.length()) {
                val pObj = photosArray.getJSONObject(i)
                val rawPhotoUrl = pObj.optString("url", "")
                if (rawPhotoUrl.isNotBlank()) {
                    val origUrl = if (rawPhotoUrl.contains("pbs.twimg.com") && !rawPhotoUrl.contains("name=")) {
                        if (rawPhotoUrl.contains("?")) "$rawPhotoUrl&name=orig" else "$rawPhotoUrl?name=orig"
                    } else rawPhotoUrl
                    imageOptions += QualityOption(
                        id = "x_img_$i",
                        format = MediaFormat.IMAGE,
                        label = if (photosArray.length() > 1) "Foto ${i + 1} (Asli/4K)" else "Foto Resolusi Asli",
                        subLabel = "JPG • Kualitas Penuh Tanpa Kompresi",
                        resolutionOrBitrate = "Orig${i + 1}",
                        downloadUrl = origUrl,
                        fileExtension = guessImageExtension(origUrl),
                        isNoWatermark = true,
                        previewUrl = rawPhotoUrl,
                        isRecommended = i == 0
                    )
                }
            }
        }

        val videoOptions = mutableListOf<QualityOption>()
        val livePhotoOptions = mutableListOf<QualityOption>()
        var videoThumb: String? = null
        var videoDuration: Int? = null

        if (videosArray != null && videosArray.length() > 0) {
            val firstVideo = videosArray.getJSONObject(0)
            videoThumb = firstVideo.optString("thumbnail_url", "").takeIf { it.isNotBlank() }
            videoDuration = firstVideo.optDouble("duration", 0.0).toInt().takeIf { it > 0 }
            val mediaType = firstVideo.optString("type", "video").lowercase()

            val variants = firstVideo.optJSONArray("variants") ?: JSONArray()
            val parsedVariants = mutableListOf<Triple<Int, String, String>>()
            for (i in 0 until variants.length()) {
                val item = variants.getJSONObject(i)
                val contentType = item.optString("content_type", "")
                val variantUrl = item.optString("url", "")
                if (contentType.contains("mp4") && variantUrl.isNotBlank()) {
                    val bitrate = item.optInt("bitrate", 0)
                    val dimMatch = Regex("/(\\d+)x(\\d+)/").find(variantUrl)
                    val height = dimMatch?.let {
                        minOf(it.groupValues[1].toIntOrNull() ?: 720, it.groupValues[2].toIntOrNull() ?: 720)
                    }
                    val label = when {
                        height != null && height >= 1080 -> "1080p Full HD"
                        height != null && height >= 720 -> "720p HD"
                        height != null && height >= 480 -> "480p SD"
                        height != null -> "${height}p Hemat"
                        bitrate >= 1_500_000 -> "1080p Full HD"
                        bitrate >= 700_000 -> "720p HD"
                        else -> "480p Hemat"
                    }
                    parsedVariants.add(Triple(bitrate, label, variantUrl))
                }
            }

            val distinctVariants = parsedVariants.sortedByDescending { it.first }.distinctBy { it.second }
            if (distinctVariants.isNotEmpty()) {
                distinctVariants.forEachIndexed { idx, (_, label, vUrl) ->
                    videoOptions += QualityOption(
                        id = "x_vid_$idx",
                        format = MediaFormat.MP4,
                        label = label,
                        subLabel = "MP4 • Tanpa Watermark",
                        resolutionOrBitrate = label.substringBefore(" "),
                        downloadUrl = vUrl,
                        fileExtension = "mp4",
                        isNoWatermark = true,
                        isRecommended = idx == 0
                    )
                }
            } else {
                val fallbackUrl = firstVideo.optString("url", "")
                if (fallbackUrl.isNotBlank()) {
                    videoOptions += QualityOption(
                        id = "x_vid_main",
                        format = MediaFormat.MP4,
                        label = "720p HD",
                        subLabel = "MP4 • Tanpa Watermark",
                        resolutionOrBitrate = "720p",
                        downloadUrl = fallbackUrl,
                        fileExtension = "mp4",
                        isNoWatermark = true,
                        isRecommended = true
                    )
                }
            }

            val bestVideoUrl = videoOptions.firstOrNull()?.downloadUrl
            if (bestVideoUrl != null) {
                if (videoThumb != null) {
                    livePhotoOptions += QualityOption(
                        id = "x_live_motion",
                        format = MediaFormat.LIVE_PHOTO,
                        label = "Foto Live Android (Motion JPG)",
                        subLabel = "JPG + MP4 • Tahan di Galeri/Google Photos",
                        resolutionOrBitrate = "LiveJPG",
                        downloadUrl = bestVideoUrl,
                        fileExtension = "jpg",
                        isNoWatermark = true,
                        stillImageUrlForLivePhoto = videoThumb,
                        previewUrl = videoThumb,
                        isRecommended = true
                    )
                }
                livePhotoOptions += QualityOption(
                    id = "x_live_gif_mp4",
                    format = MediaFormat.LIVE_PHOTO,
                    label = if (mediaType == "gif") "Animasi GIF / Klip Live (MP4)" else "Klip Foto Live (MP4)",
                    subLabel = "MP4 • Klip Gerak Tanpa Watermark",
                    resolutionOrBitrate = "LiveMP4",
                    downloadUrl = bestVideoUrl,
                    fileExtension = "mp4",
                    isNoWatermark = true,
                    previewUrl = videoThumb,
                    isRecommended = videoThumb == null
                )
            }
        }

        val audioOptions = if (videoOptions.isNotEmpty()) {
            listOf(
                QualityOption(
                    id = "x_audio_192",
                    format = MediaFormat.MP3,
                    label = "192 kbps Audio HQ",
                    subLabel = "M4A • Ekstrak Audio Video",
                    resolutionOrBitrate = "192k",
                    downloadUrl = videoOptions.first().downloadUrl,
                    fileExtension = "m4a",
                    isNoWatermark = true,
                    requiresAudioExtraction = true,
                    isRecommended = true
                )
            )
        } else emptyList()

        if (videoOptions.isEmpty() && imageOptions.isEmpty() && livePhotoOptions.isEmpty()) {
            throw IllegalStateException("Postingan X ini tidak memiliki video atau gambar.")
        }

        return ResolvedMedia(
            originalUrl = url,
            platform = SocialPlatform.X_TWITTER,
            title = title.take(120),
            authorName = authorName,
            authorHandle = authorHandle,
            thumbnailUrl = videoThumb ?: imageOptions.firstOrNull()?.previewUrl,
            durationSeconds = videoDuration,
            videoOptions = videoOptions,
            audioOptions = audioOptions,
            imageOptions = imageOptions,
            livePhotoOptions = livePhotoOptions,
            isNoWatermarkVerified = true,
            sourceEngine = "FxTwitter API"
        )
    }

    private fun resolveReddit(url: String): ResolvedMedia {
        val cleanUrl = url.substringBefore("?").trimEnd('/')
        val jsonText = fetchText("$cleanUrl.json", MOBILE_USER_AGENT)
        val arr = JSONArray(jsonText)
        val postData = arr.getJSONObject(0)
            .getJSONObject("data")
            .getJSONArray("children")
            .getJSONObject(0)
            .getJSONObject("data")

        val title = postData.optString("title", "Postingan Reddit")
        val author = postData.optString("author", "redditor")
        val thumb = postData.optString("thumbnail", "").takeIf { it.startsWith("http") }

        val videoOptions = mutableListOf<QualityOption>()
        val audioOptions = mutableListOf<QualityOption>()
        val imageOptions = mutableListOf<QualityOption>()
        val livePhotoOptions = mutableListOf<QualityOption>()

        val redditVideo = postData.optJSONObject("secure_media")?.optJSONObject("reddit_video")
            ?: postData.optJSONObject("media")?.optJSONObject("reddit_video")

        var duration: Int? = null
        if (redditVideo != null) {
            val fallbackUrl = redditVideo.optString("fallback_url", "").substringBefore("?")
            if (fallbackUrl.isNotBlank()) {
                duration = redditVideo.optInt("duration", 0).takeIf { it > 0 }
                val isGif = redditVideo.optBoolean("is_gif", false)
                val baseDir = fallbackUrl.substringBeforeLast("/")

                videoOptions += QualityOption(
                    id = "rd_720",
                    format = MediaFormat.MP4,
                    label = "720p HD",
                    subLabel = "MP4 • Tanpa Watermark",
                    resolutionOrBitrate = "720p",
                    downloadUrl = fallbackUrl,
                    fileExtension = "mp4",
                    isNoWatermark = true,
                    isRecommended = true
                )
                if (!isGif) {
                    audioOptions += QualityOption(
                        id = "rd_audio",
                        format = MediaFormat.MP3,
                        label = "128 kbps Audio",
                        subLabel = "M4A • Trek Audio Reddit",
                        resolutionOrBitrate = "128k",
                        downloadUrl = "$baseDir/DASH_AUDIO_128.mp4",
                        fileExtension = "m4a",
                        isNoWatermark = true,
                        isRecommended = true
                    )
                }
                if (thumb != null) {
                    livePhotoOptions += QualityOption(
                        id = "rd_live_motion",
                        format = MediaFormat.LIVE_PHOTO,
                        label = "Foto Live Android (Motion JPG)",
                        subLabel = "JPG + MP4 • Tahan di Galeri/Google Photos",
                        resolutionOrBitrate = "LiveJPG",
                        downloadUrl = fallbackUrl,
                        fileExtension = "jpg",
                        isNoWatermark = true,
                        stillImageUrlForLivePhoto = thumb,
                        previewUrl = thumb,
                        isRecommended = true
                    )
                }
                livePhotoOptions += QualityOption(
                    id = "rd_live_mp4",
                    format = MediaFormat.LIVE_PHOTO,
                    label = if (isGif) "GIF / Klip Live (MP4)" else "Klip Foto Live (MP4)",
                    subLabel = "MP4 • Klip Gerak Tanpa Watermark",
                    resolutionOrBitrate = "LiveMP4",
                    downloadUrl = fallbackUrl,
                    fileExtension = "mp4",
                    isNoWatermark = true,
                    previewUrl = thumb,
                    isRecommended = thumb == null
                )
            }
        }

        val mediaMetadata = postData.optJSONObject("media_metadata")
        if (mediaMetadata != null) {
            val keys = mediaMetadata.keys()
            var idx = 0
            while (keys.hasNext()) {
                val key = keys.next()
                val item = mediaMetadata.optJSONObject(key)
                val imgUrl = item?.optJSONObject("s")?.optString("u", "")?.let(::unescapeHtml)
                if (!imgUrl.isNullOrBlank() && imgUrl.startsWith("http")) {
                    imageOptions += QualityOption(
                        id = "rd_gal_$idx",
                        format = MediaFormat.IMAGE,
                        label = "Foto Galeri ${idx + 1}",
                        subLabel = "JPG/PNG • Resolusi Penuh",
                        resolutionOrBitrate = "Gal${idx + 1}",
                        downloadUrl = imgUrl,
                        fileExtension = guessImageExtension(imgUrl),
                        isNoWatermark = true,
                        previewUrl = imgUrl,
                        isRecommended = idx == 0
                    )
                    idx++
                }
            }
        }

        val destUrl = postData.optString("url_overridden_by_dest", "")
        if (imageOptions.isEmpty() && destUrl.lowercase().matches(Regex(".*\\.(jpg|jpeg|png|webp|gif)(\\?.*)?$"))) {
            val cleanImg = unescapeHtml(destUrl)
            val ext = guessImageExtension(cleanImg)
            if (ext == "gif") {
                livePhotoOptions += QualityOption(
                    id = "rd_single_gif",
                    format = MediaFormat.LIVE_PHOTO,
                    label = "GIF Animasi Asli",
                    subLabel = "GIF • Animasi Bergerak",
                    resolutionOrBitrate = "GIF",
                    downloadUrl = cleanImg,
                    fileExtension = "gif",
                    isNoWatermark = true,
                    previewUrl = cleanImg,
                    isRecommended = true
                )
            }
            imageOptions += QualityOption(
                id = "rd_single_img",
                format = MediaFormat.IMAGE,
                label = "Gambar Resolusi Asli",
                subLabel = "${ext.uppercase()} • Kualitas Penuh",
                resolutionOrBitrate = "Asli",
                downloadUrl = cleanImg,
                fileExtension = ext,
                isNoWatermark = true,
                previewUrl = cleanImg,
                isRecommended = true
            )
        }

        if (videoOptions.isEmpty() && imageOptions.isEmpty() && livePhotoOptions.isEmpty()) {
            throw IllegalStateException("Postingan Reddit ini tidak memiliki video atau gambar.")
        }

        return ResolvedMedia(
            originalUrl = url,
            platform = SocialPlatform.REDDIT,
            title = title.take(120),
            authorName = "u/$author",
            authorHandle = "r/${postData.optString("subreddit", "reddit")}",
            thumbnailUrl = thumb ?: imageOptions.firstOrNull()?.previewUrl,
            durationSeconds = duration,
            videoOptions = videoOptions,
            audioOptions = audioOptions,
            imageOptions = imageOptions,
            livePhotoOptions = livePhotoOptions,
            isNoWatermarkVerified = true,
            sourceEngine = "Reddit JSON"
        )
    }

    private fun resolveViaCobalt(
        url: String,
        platform: SocialPlatform,
        cobaltEndpoint: String
    ): ResolvedMedia {
        val endpoint = cobaltEndpoint.trimEnd('/')
        val payloadVideo = JSONObject().apply {
            put("url", url)
            put("videoQuality", "1080")
            put("downloadMode", "auto")
            put("tiktokFullAudio", true)
        }
        val videoResp = postJson(endpoint, payloadVideo)
        val status = videoResp.optString("status", "")
        if (status == "error") {
            throw IllegalStateException(
                videoResp.optJSONObject("error")?.optString("code") ?: "Cobalt gagal memproses tautan."
            )
        }

        val imageOptions = mutableListOf<QualityOption>()
        val videoOptions = mutableListOf<QualityOption>()
        val picker = videoResp.optJSONArray("picker")
        if (status == "picker" && picker != null) {
            for (i in 0 until picker.length()) {
                val p = picker.getJSONObject(i)
                val pUrl = p.optString("url", "")
                val pType = p.optString("type", "photo")
                if (pUrl.isNotBlank()) {
                    if (pType == "photo") {
                        imageOptions += QualityOption(
                            id = "cobalt_img_$i",
                            format = MediaFormat.IMAGE,
                            label = "Foto ${i + 1} (HD)",
                            subLabel = "JPG • Tanpa Watermark",
                            resolutionOrBitrate = "Foto${i + 1}",
                            downloadUrl = pUrl,
                            fileExtension = guessImageExtension(pUrl),
                            isNoWatermark = true,
                            previewUrl = pUrl,
                            isRecommended = i == 0
                        )
                    } else {
                        videoOptions += QualityOption(
                            id = "cobalt_vid_$i",
                            format = MediaFormat.MP4,
                            label = "Video ${i + 1} (1080p)",
                            subLabel = "MP4 • Tanpa Watermark",
                            resolutionOrBitrate = "1080p",
                            downloadUrl = pUrl,
                            fileExtension = "mp4",
                            isNoWatermark = true,
                            isRecommended = i == 0
                        )
                    }
                }
            }
        }

        val videoUrl = videoResp.optString("url", "")
        val filename = videoResp.optString("filename", "${platform.displayName}_ClipFetch.mp4")

        val payloadAudio = JSONObject().apply {
            put("url", url)
            put("downloadMode", "audio")
            put("audioFormat", "mp3")
            put("audioBitrate", "320")
        }
        val audioUrl = runCatching {
            postJson(endpoint, payloadAudio).optString("url", "")
        }.getOrDefault("")

        if (videoUrl.isNotBlank() && videoOptions.isEmpty()) {
            videoOptions += QualityOption(
                id = "cobalt_1080",
                format = MediaFormat.MP4,
                label = "1080p Full HD",
                subLabel = "MP4 • Tanpa Watermark",
                resolutionOrBitrate = "1080p",
                downloadUrl = videoUrl,
                fileExtension = "mp4",
                isNoWatermark = true,
                isRecommended = true
            )
        }

        val audioOptions = buildList {
            if (audioUrl.isNotBlank()) {
                add(
                    QualityOption(
                        id = "cobalt_mp3_320",
                        format = MediaFormat.MP3,
                        label = "320 kbps MP3 HQ",
                        subLabel = "MP3 • Audio Kualitas Tinggi",
                        resolutionOrBitrate = "320k",
                        downloadUrl = audioUrl,
                        fileExtension = "mp3",
                        isNoWatermark = true,
                        isRecommended = true
                    )
                )
            } else if (videoUrl.isNotBlank()) {
                add(
                    QualityOption(
                        id = "cobalt_audio_extract",
                        format = MediaFormat.MP3,
                        label = "192 kbps Audio HQ",
                        subLabel = "M4A • Ekstrak Audio",
                        resolutionOrBitrate = "192k",
                        downloadUrl = videoUrl,
                        fileExtension = "m4a",
                        isNoWatermark = true,
                        requiresAudioExtraction = true,
                        isRecommended = true
                    )
                )
            }
        }

        if (videoOptions.isEmpty() && audioOptions.isEmpty() && imageOptions.isEmpty()) {
            throw IllegalStateException("Server Cobalt tidak mengembalikan tautan unduhan.")
        }

        return ResolvedMedia(
            originalUrl = url,
            platform = platform,
            title = filename.substringBeforeLast(".").replace("_", " "),
            authorName = platform.displayName,
            thumbnailUrl = imageOptions.firstOrNull()?.previewUrl,
            videoOptions = videoOptions,
            audioOptions = audioOptions,
            imageOptions = imageOptions,
            isNoWatermarkVerified = true,
            sourceEngine = "Cobalt Server"
        )
    }

    private fun resolveDirectMedia(url: String): ResolvedMedia {
        val headReq = Request.Builder()
            .url(url)
            .header("User-Agent", MOBILE_USER_AGENT)
            .head()
            .build()
        val (contentType, contentLength) = client.newCall(headReq).execute().use { resp ->
            val type = resp.header("Content-Type").orEmpty().lowercase()
            val len = resp.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0 }
            type to len
        }

        val lowerUrl = url.lowercase()
        val isGif = contentType.contains("image/gif") || lowerUrl.matches(Regex(".*\\.gif(\\?.*)?$"))
        val isImage = contentType.startsWith("image/") ||
            lowerUrl.matches(Regex(".*\\.(jpg|jpeg|png|webp|gif)(\\?.*)?$"))
        val isAudio = contentType.startsWith("audio/") ||
            lowerUrl.matches(Regex(".*\\.(mp3|m4a|aac)(\\?.*)?$"))
        val fileName = URLDecoder.decode(
            url.substringAfterLast("/").substringBefore("?").ifBlank { "Media_Langsung" },
            "UTF-8"
        )

        return when {
            isGif -> ResolvedMedia(
                originalUrl = url,
                platform = SocialPlatform.DIRECT_MEDIA,
                title = fileName,
                authorName = "Sumber Langsung",
                thumbnailUrl = url,
                imageOptions = listOf(
                    QualityOption(
                        id = "direct_gif_img",
                        format = MediaFormat.IMAGE,
                        label = "Gambar GIF Asli",
                        subLabel = "GIF • Kualitas Penuh",
                        resolutionOrBitrate = "GIF",
                        downloadUrl = url,
                        fileExtension = "gif",
                        estimatedSizeBytes = contentLength,
                        isNoWatermark = true,
                        previewUrl = url,
                        isRecommended = true
                    )
                ),
                livePhotoOptions = listOf(
                    QualityOption(
                        id = "direct_gif_live",
                        format = MediaFormat.LIVE_PHOTO,
                        label = "Foto Live / GIF Animasi",
                        subLabel = "GIF • Animasi Bergerak",
                        resolutionOrBitrate = "LiveGIF",
                        downloadUrl = url,
                        fileExtension = "gif",
                        estimatedSizeBytes = contentLength,
                        isNoWatermark = true,
                        previewUrl = url,
                        isRecommended = true
                    )
                ),
                isNoWatermarkVerified = true,
                sourceEngine = "Direct HTTP"
            )

            isImage -> {
                val ext = when {
                    contentType.contains("png") || lowerUrl.contains(".png") -> "png"
                    contentType.contains("webp") || lowerUrl.contains(".webp") -> "webp"
                    else -> "jpg"
                }
                ResolvedMedia(
                    originalUrl = url,
                    platform = SocialPlatform.DIRECT_MEDIA,
                    title = fileName,
                    authorName = "Sumber Langsung",
                    thumbnailUrl = url,
                    imageOptions = listOf(
                        QualityOption(
                            id = "direct_image",
                            format = MediaFormat.IMAGE,
                            label = "Gambar Asli (${ext.uppercase()})",
                            subLabel = "${ext.uppercase()} • Resolusi Penuh",
                            resolutionOrBitrate = "Asli",
                            downloadUrl = url,
                            fileExtension = ext,
                            estimatedSizeBytes = contentLength,
                            isNoWatermark = true,
                            previewUrl = url,
                            isRecommended = true
                        )
                    ),
                    isNoWatermarkVerified = true,
                    sourceEngine = "Direct HTTP"
                )
            }

            isAudio -> {
                val ext = when {
                    lowerUrl.contains(".mp3") || contentType.contains("mpeg") -> "mp3"
                    lowerUrl.contains(".m4a") -> "m4a"
                    else -> "mp3"
                }
                ResolvedMedia(
                    originalUrl = url,
                    platform = SocialPlatform.DIRECT_MEDIA,
                    title = fileName,
                    authorName = "Sumber Langsung",
                    audioOptions = listOf(
                        QualityOption(
                            id = "direct_audio",
                            format = MediaFormat.MP3,
                            label = "Audio Asli (${ext.uppercase()})",
                            subLabel = "${ext.uppercase()} • Unduhan Langsung",
                            resolutionOrBitrate = "Asli",
                            downloadUrl = url,
                            fileExtension = ext,
                            estimatedSizeBytes = contentLength,
                            isNoWatermark = true,
                            isRecommended = true
                        )
                    ),
                    isNoWatermarkVerified = true,
                    sourceEngine = "Direct HTTP"
                )
            }

            else -> ResolvedMedia(
                originalUrl = url,
                platform = SocialPlatform.DIRECT_MEDIA,
                title = fileName,
                authorName = "Sumber Langsung",
                videoOptions = listOf(
                    QualityOption(
                        id = "direct_video",
                        format = MediaFormat.MP4,
                        label = "Kualitas Asli (MP4)",
                        subLabel = "MP4 • Unduhan Langsung Cepat",
                        resolutionOrBitrate = "Asli",
                        downloadUrl = url,
                        fileExtension = "mp4",
                        estimatedSizeBytes = contentLength,
                        isNoWatermark = true,
                        isRecommended = true
                    )
                ),
                audioOptions = listOf(
                    QualityOption(
                        id = "direct_extract",
                        format = MediaFormat.MP3,
                        label = "192 kbps Audio HQ",
                        subLabel = "M4A • Ekstrak Audio dari Video",
                        resolutionOrBitrate = "192k",
                        downloadUrl = url,
                        fileExtension = "m4a",
                        isNoWatermark = true,
                        requiresAudioExtraction = true,
                        isRecommended = true
                    )
                ),
                isNoWatermarkVerified = true,
                sourceEngine = "Direct HTTP"
            )
        }
    }

    private fun resolveAdultVideo(url: String): ResolvedMedia {
        return runCatching {
            resolveGenericOrOpenGraph(url, SocialPlatform.ADULT_VIDEO)
        }.getOrElse {
            throw IllegalStateException(
                "Situs video terdeteksi, tetapi tautan media publik tidak tersedia. " +
                    "Coba atur server Cobalt yang mendukung situs ini di Setelan. " +
                    "Konten privat, berbayar, atau dilindungi DRM tidak dapat diekstrak.",
                it
            )
        }
    }

    private fun extractPublicVideoSource(pageUrl: String, html: String): String? {
        val sourcePatterns = listOf(
            Regex("""<video\\b[^>]*\\bsrc\\s*=\\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""<source\\b[^>]*\\bsrc\\s*=\\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""["'](?:contentUrl|videoUrl|file)["']\\s*:\\s*["'](https?://[^"']+\\.(?:mp4|webm)(?:\\?[^"']*)?)["']""", RegexOption.IGNORE_CASE)
        )
        for (pattern in sourcePatterns) {
            val raw = pattern.find(html)?.groupValues?.getOrNull(1) ?: continue
            val candidate = unescapeHtml(unescapeJsonUrl(raw)).trim()
            val absolute = runCatching { java.net.URL(java.net.URL(pageUrl), candidate).toString() }
                .getOrDefault(candidate)
            val path = runCatching { java.net.URI(absolute).path.lowercase() }.getOrDefault("")
            if ((path.endsWith(".mp4") || path.endsWith(".webm")) &&
                absolute.startsWith("https://", ignoreCase = true)
            ) return absolute
        }
        return null
    }

    private fun resolveGenericOrOpenGraph(url: String, platform: SocialPlatform): ResolvedMedia {
        val html = fetchText(url, MOBILE_USER_AGENT)
        val ogVideo = extractMetaContent(html, "og:video:secure_url")
            ?: extractMetaContent(html, "og:video")
            ?: Regex("\"(?:hd_src_no_ratelimit|hd_src|sd_src|playable_url_quality_hd|playable_url)\"\\s*:\\s*\"([^\"]+)\"")
                .find(html)?.groupValues?.getOrNull(1)?.let(::unescapeJsonUrl)
            ?: if (platform == SocialPlatform.ADULT_VIDEO) extractPublicVideoSource(url, html) else null

        val ogImage = extractMetaContent(html, "og:image:secure_url")
            ?: extractMetaContent(html, "og:image")

        if (ogVideo.isNullOrBlank() && ogImage.isNullOrBlank()) {
            val hint = when (platform) {
                SocialPlatform.YOUTUBE -> "YouTube memerlukan server Cobalt di Setelan agar stream HD & MP3 dapat diekstrak."
                SocialPlatform.FACEBOOK -> "Video Facebook ini privat atau memerlukan server Cobalt di Setelan."
                else -> "Media video atau gambar tidak ditemukan pada tautan tersebut. Pastikan postingan bersifat publik."
            }
            throw IllegalStateException(hint)
        }

        val cleanVideoUrl = ogVideo?.let(::unescapeHtml)
        val cleanImageUrl = ogImage?.let(::unescapeHtml)
        val title = extractMetaContent(html, "og:title")?.let(::unescapeHtml)
            ?: "Media ${platform.displayName}"

        val videoOptions = if (!cleanVideoUrl.isNullOrBlank()) {
            listOf(
                QualityOption(
                    id = "og_vid",
                    format = MediaFormat.MP4,
                    label = "HD Asli",
                    subLabel = "MP4 • Tanpa Watermark",
                    resolutionOrBitrate = "HD",
                    downloadUrl = cleanVideoUrl,
                    fileExtension = "mp4",
                    isNoWatermark = true,
                    isRecommended = true
                )
            )
        } else emptyList()

        val audioOptions = if (!cleanVideoUrl.isNullOrBlank()) {
            listOf(
                QualityOption(
                    id = "og_audio",
                    format = MediaFormat.MP3,
                    label = "192 kbps Audio HQ",
                    subLabel = "M4A • Ekstrak Audio",
                    resolutionOrBitrate = "192k",
                    downloadUrl = cleanVideoUrl,
                    fileExtension = "m4a",
                    isNoWatermark = true,
                    requiresAudioExtraction = true,
                    isRecommended = true
                )
            )
        } else emptyList()

        val imageOptions = if (!cleanImageUrl.isNullOrBlank()) {
            listOf(
                QualityOption(
                    id = "og_img",
                    format = MediaFormat.IMAGE,
                    label = "Gambar HD Asli",
                    subLabel = "JPG • Resolusi Penuh",
                    resolutionOrBitrate = "GambarHD",
                    downloadUrl = cleanImageUrl,
                    fileExtension = guessImageExtension(cleanImageUrl),
                    isNoWatermark = true,
                    previewUrl = cleanImageUrl,
                    isRecommended = true
                )
            )
        } else emptyList()

        val livePhotoOptions = if (!cleanVideoUrl.isNullOrBlank() && !cleanImageUrl.isNullOrBlank()) {
            listOf(
                QualityOption(
                    id = "og_live_motion",
                    format = MediaFormat.LIVE_PHOTO,
                    label = "Foto Live Android (Motion JPG)",
                    subLabel = "JPG + MP4 • Tahan di Galeri/Google Photos",
                    resolutionOrBitrate = "LiveJPG",
                    downloadUrl = cleanVideoUrl,
                    fileExtension = "jpg",
                    isNoWatermark = true,
                    stillImageUrlForLivePhoto = cleanImageUrl,
                    previewUrl = cleanImageUrl,
                    isRecommended = true
                )
            )
        } else emptyList()

        return ResolvedMedia(
            originalUrl = url,
            platform = platform,
            title = title.take(120),
            authorName = platform.displayName,
            thumbnailUrl = cleanImageUrl,
            videoOptions = videoOptions,
            audioOptions = audioOptions,
            imageOptions = imageOptions,
            livePhotoOptions = livePhotoOptions,
            isNoWatermarkVerified = true,
            sourceEngine = "OpenGraph Extractor"
        )
    }

    private fun guessImageExtension(url: String): String {
        val clean = url.substringBefore("?").lowercase()
        return when {
            clean.endsWith(".png") -> "png"
            clean.endsWith(".webp") -> "webp"
            clean.endsWith(".gif") -> "gif"
            else -> "jpg"
        }
    }

    private fun fetchText(url: String, userAgent: String): String {
        return fetchTextWithHeaders(
            url,
            mapOf(
                "User-Agent" to userAgent,
                "Accept-Language" to "id-ID,id;q=0.9,en-US;q=0.8,en;q=0.7"
            )
        )
    }

    private fun fetchTextWithHeaders(url: String, headers: Map<String, String>): String {
        val builder = Request.Builder().url(url).get()
        headers.forEach { (k, v) -> builder.header(k, v) }
        if (!headers.containsKey("User-Agent")) {
            builder.header("User-Agent", DESKTOP_USER_AGENT)
        }
        return client.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("Gagal mengakses tautan (HTTP ${resp.code})")
            }
            resp.body?.string().orEmpty()
        }
    }

    private fun postJson(url: String, json: JSONObject): JSONObject {
        val mediaType = "application/json; charset=utf-8".toMediaType()
        val body = json.toString().toRequestBody(mediaType)
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .post(body)
            .build()
        return client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful && raw.isBlank()) {
                throw IllegalStateException("Server Cobalt merespons HTTP ${resp.code}")
            }
            JSONObject(raw)
        }
    }

    private fun extractMetaContent(html: String, property: String): String? {
        val pattern1 = Regex(
            "<meta[^>]+(?:property|name)=[\"']${Regex.escape(property)}[\"'][^>]+content=[\"']([^\"']+)[\"']",
            RegexOption.IGNORE_CASE
        )
        val pattern2 = Regex(
            "<meta[^>]+content=[\"']([^\"']+)[\"'][^>]+(?:property|name)=[\"']${Regex.escape(property)}[\"']",
            RegexOption.IGNORE_CASE
        )
        return (pattern1.find(html) ?: pattern2.find(html))?.groupValues?.getOrNull(1)
    }

    private fun unescapeJsonUrl(raw: String): String {
        return raw
            .replace("\\/", "/")
            .replace("\\u0026", "&")
            .replace("\\u002F", "/")
            .replace("\\u003d", "=")
            .replace("\\u003D", "=")
    }

    private fun unescapeHtml(raw: String): String {
        return raw
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
    }
}
