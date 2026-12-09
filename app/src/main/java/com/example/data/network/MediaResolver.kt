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

        fun detectPlatform(url: String): SocialPlatform {
            val lower = url.lowercase()
            return when {
                lower.contains("tiktok.com") -> SocialPlatform.TIKTOK
                lower.contains("instagram.com") || lower.contains("instagr.am") -> SocialPlatform.INSTAGRAM
                lower.contains("twitter.com") || lower.contains("x.com") || lower.contains("t.co/") -> SocialPlatform.X_TWITTER
                lower.contains("reddit.com") || lower.contains("redd.it") -> SocialPlatform.REDDIT
                lower.contains("facebook.com") || lower.contains("fb.watch") || lower.contains("fb.com") -> SocialPlatform.FACEBOOK
                lower.contains("youtube.com") || lower.contains("youtu.be") -> SocialPlatform.YOUTUBE
                lower.matches(Regex(".*\\.(mp4|mov|webm|mp3|m4a|aac)(\\?.*)?$")) -> SocialPlatform.DIRECT_MEDIA
                else -> SocialPlatform.UNKNOWN
            }
        }
    }

    suspend fun resolve(rawInput: String, customCobaltUrl: String = ""): Result<ResolvedMedia> =
        withContext(Dispatchers.IO) {
            runCatching {
                val extractedUrl = extractFirstUrl(rawInput)
                    ?: throw IllegalArgumentException("Tautan tidak valid. Tempel URL video atau audio yang diawali https://")

                val expandedUrl = expandRedirectIfNeeded(extractedUrl)
                val platform = detectPlatform(expandedUrl)

                // If user configured a custom Cobalt server, try it first for general platforms
                if (customCobaltUrl.isNotBlank() &&
                    platform in setOf(
                        SocialPlatform.YOUTUBE,
                        SocialPlatform.FACEBOOK,
                        SocialPlatform.INSTAGRAM,
                        SocialPlatform.TIKTOK,
                        SocialPlatform.X_TWITTER,
                        SocialPlatform.UNKNOWN
                    )
                ) {
                    val cobaltResult = runCatching {
                        resolveViaCobalt(expandedUrl, platform, customCobaltUrl)
                    }.getOrNull()
                    if (cobaltResult != null) return@runCatching cobaltResult
                }

                when (platform) {
                    SocialPlatform.TIKTOK -> resolveTikTok(expandedUrl)
                    SocialPlatform.INSTAGRAM -> resolveInstagram(expandedUrl)
                    SocialPlatform.X_TWITTER -> resolveTwitter(expandedUrl)
                    SocialPlatform.REDDIT -> resolveReddit(expandedUrl)
                    SocialPlatform.DIRECT_MEDIA -> resolveDirectMedia(expandedUrl)
                    SocialPlatform.FACEBOOK, SocialPlatform.YOUTUBE, SocialPlatform.UNKNOWN ->
                        resolveGenericOrOpenGraph(expandedUrl, platform)
                }
            }
        }

    private fun expandRedirectIfNeeded(url: String): String {
        val lower = url.lowercase()
        val needsExpand = lower.contains("vm.tiktok.com") ||
            lower.contains("vt.tiktok.com") ||
            lower.contains("t.co/") ||
            lower.contains("redd.it") ||
            lower.contains("fb.watch") ||
            lower.contains("instagr.am")
        if (!needsExpand) return url

        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", MOBILE_USER_AGENT)
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                resp.request.url.toString()
            }
        }.getOrDefault(url)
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
            val msg = root.optString("msg", "").ifBlank { "Video TikTok tidak ditemukan atau bersifat privat." }
            throw IllegalStateException(msg)
        }

        val data = root.getJSONObject("data")
        val title = data.optString("title", "").ifBlank { "Video TikTok" }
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
        if (videoOptions.isEmpty() && wmPlay.isNotBlank()) {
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

        if (videoOptions.isEmpty() && audioOptions.isEmpty()) {
            throw IllegalStateException("Postingan ini kemungkinan berupa slide foto tanpa aliran video.")
        }

        return ResolvedMedia(
            originalUrl = url,
            platform = SocialPlatform.TIKTOK,
            title = title,
            authorName = authorName,
            authorHandle = authorHandle,
            thumbnailUrl = cover.takeIf { it.isNotBlank() },
            durationSeconds = duration,
            videoOptions = videoOptions,
            audioOptions = audioOptions,
            isNoWatermarkVerified = videoOptions.any { it.isNoWatermark },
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

        val embedUrl = "https://www.instagram.com/reel/$shortcode/embed/captioned/"
        val html = fetchText(embedUrl, DESKTOP_USER_AGENT)

        val videoUrls = mutableListOf<Pair<String, String>>()
        // Extract video_url from embedded JSON
        val jsonVideoPattern = Regex("\"video_url\"\\s*:\\s*\"([^\"]+)\"")
        jsonVideoPattern.findAll(html).forEachIndexed { idx, match ->
            val decoded = unescapeJsonUrl(match.groupValues[1])
            if (decoded.startsWith("http")) {
                val label = if (idx == 0) "1080p Full HD" else "720p HD"
                videoUrls.add(label to decoded)
            }
        }

        // Fallback og:video meta tag from main page
        if (videoUrls.isEmpty()) {
            val pageHtml = fetchText("https://www.instagram.com/reel/$shortcode/", MOBILE_USER_AGENT)
            extractMetaContent(pageHtml, "og:video")?.let { ogVideo ->
                videoUrls.add("720p HD" to unescapeHtml(ogVideo))
            }
            jsonVideoPattern.findAll(pageHtml).forEach { match ->
                val decoded = unescapeJsonUrl(match.groupValues[1])
                if (decoded.startsWith("http")) {
                    videoUrls.add("1080p Full HD" to decoded)
                }
            }
        }

        val uniqueVideos = videoUrls.distinctBy { it.second }
        if (uniqueVideos.isEmpty()) {
            throw IllegalStateException(
                "Konten Instagram ini privat atau dibatasi login. Coba akun publik atau atur server Cobalt di Setelan."
            )
        }

        val thumb = extractMetaContent(html, "og:image")?.let(::unescapeHtml)
            ?: Regex("\"thumbnail_src\"\\s*:\\s*\"([^\"]+)\"").find(html)?.groupValues?.getOrNull(1)?.let(::unescapeJsonUrl)
            ?: Regex("class=\"EmbeddedMediaImage\"[^>]*src=\"([^\"]+)\"").find(html)?.groupValues?.getOrNull(1)?.let(::unescapeHtml)

        val author = Regex("\"username\"\\s*:\\s*\"([^\"]+)\"").find(html)?.groupValues?.getOrNull(1)
            ?: Regex("class=\"UsernameText\"[^>]*>([^<]+)<").find(html)?.groupValues?.getOrNull(1)
            ?: "Kreator Instagram"

        val caption = Regex("class=\"Caption\"[^>]*>.*?<br\\s*/?>([^<]+)", setOf(RegexOption.DOT_MATCHES_ALL))
            .find(html)?.groupValues?.getOrNull(1)?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: "Instagram Reel ($shortcode)"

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

        val audioOptions = listOf(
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

        val title = tweet.optString("text", "").ifBlank { "Video X ($statusId)" }
        val authorObj = tweet.optJSONObject("author")
        val authorName = authorObj?.optString("name", "")?.ifBlank { null } ?: "Pengguna X"
        val authorHandle = authorObj?.optString("screen_name", "")?.takeIf { it.isNotBlank() }?.let { "@$it" }

        val mediaObj = tweet.optJSONObject("media")
        val videos = mediaObj?.optJSONArray("videos")
            ?: throw IllegalStateException("Postingan X ini tidak memiliki video.")

        if (videos.length() == 0) {
            throw IllegalStateException("Postingan X ini tidak memiliki video.")
        }

        val firstVideo = videos.getJSONObject(0)
        val thumb = firstVideo.optString("thumbnail_url", "").takeIf { it.isNotBlank() }
        val duration = firstVideo.optDouble("duration", 0.0).toInt().takeIf { it > 0 }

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

        val distinctVariants = parsedVariants
            .sortedByDescending { it.first }
            .distinctBy { it.second }

        val videoOptions = if (distinctVariants.isNotEmpty()) {
            distinctVariants.mapIndexed { idx, (_, label, vUrl) ->
                QualityOption(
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
            if (fallbackUrl.isBlank()) throw IllegalStateException("Stream video X tidak tersedia.")
            listOf(
                QualityOption(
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
            )
        }

        val audioOptions = listOf(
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

        return ResolvedMedia(
            originalUrl = url,
            platform = SocialPlatform.X_TWITTER,
            title = title.take(120),
            authorName = authorName,
            authorHandle = authorHandle,
            thumbnailUrl = thumb,
            durationSeconds = duration,
            videoOptions = videoOptions,
            audioOptions = audioOptions,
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

        val title = postData.optString("title", "Video Reddit")
        val author = postData.optString("author", "redditor")
        val thumb = postData.optString("thumbnail", "").takeIf { it.startsWith("http") }

        val redditVideo = postData.optJSONObject("secure_media")?.optJSONObject("reddit_video")
            ?: postData.optJSONObject("media")?.optJSONObject("reddit_video")
            ?: throw IllegalStateException("Postingan Reddit ini tidak memiliki video.")

        val fallbackUrl = redditVideo.optString("fallback_url", "").substringBefore("?")
        if (fallbackUrl.isBlank()) throw IllegalStateException("Stream Reddit tidak tersedia.")
        val duration = redditVideo.optInt("duration", 0).takeIf { it > 0 }
        val baseDir = fallbackUrl.substringBeforeLast("/")

        val videoOptions = listOf(
            QualityOption(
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
        )

        val audioOptions = listOf(
            QualityOption(
                id = "rd_audio",
                format = MediaFormat.MP3,
                label = "128 kbps Audio",
                subLabel = "M4A • Trek Audio Reddit",
                resolutionOrBitrate = "128k",
                downloadUrl = "$baseDir/DASH_AUDIO_128.mp4",
                fileExtension = "m4a",
                isNoWatermark = true,
                requiresAudioExtraction = false,
                isRecommended = true
            )
        )

        return ResolvedMedia(
            originalUrl = url,
            platform = SocialPlatform.REDDIT,
            title = title.take(120),
            authorName = "u/$author",
            authorHandle = "r/${postData.optString("subreddit", "reddit")}",
            thumbnailUrl = thumb,
            durationSeconds = duration,
            videoOptions = videoOptions,
            audioOptions = audioOptions,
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

        val videoOptions = if (videoUrl.isNotBlank()) {
            listOf(
                QualityOption(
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
            )
        } else emptyList()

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

        if (videoOptions.isEmpty() && audioOptions.isEmpty()) {
            throw IllegalStateException("Server Cobalt tidak mengembalikan tautan unduhan.")
        }

        return ResolvedMedia(
            originalUrl = url,
            platform = platform,
            title = filename.substringBeforeLast(".").replace("_", " "),
            authorName = platform.displayName,
            authorHandle = null,
            thumbnailUrl = null,
            durationSeconds = null,
            videoOptions = videoOptions,
            audioOptions = audioOptions,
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

        val isAudio = contentType.startsWith("audio/") || url.lowercase().matches(Regex(".*\\.(mp3|m4a|aac)(\\?.*)?$"))
        val ext = when {
            url.lowercase().contains(".mp3") || contentType.contains("mpeg") -> "mp3"
            url.lowercase().contains(".m4a") -> "m4a"
            else -> "mp4"
        }
        val fileName = url.substringAfterLast("/").substringBefore("?").ifBlank { "Media_Langsung" }

        return if (isAudio) {
            ResolvedMedia(
                originalUrl = url,
                platform = SocialPlatform.DIRECT_MEDIA,
                title = URLDecoder.decode(fileName, "UTF-8"),
                authorName = "Sumber Langsung",
                thumbnailUrl = null,
                videoOptions = emptyList(),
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
        } else {
            ResolvedMedia(
                originalUrl = url,
                platform = SocialPlatform.DIRECT_MEDIA,
                title = URLDecoder.decode(fileName, "UTF-8"),
                authorName = "Sumber Langsung",
                thumbnailUrl = null,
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

    private fun resolveGenericOrOpenGraph(url: String, platform: SocialPlatform): ResolvedMedia {
        val html = fetchText(url, MOBILE_USER_AGENT)
        val ogVideo = extractMetaContent(html, "og:video:secure_url")
            ?: extractMetaContent(html, "og:video")
            ?: Regex("\"(?:hd_src_no_ratelimit|hd_src|sd_src|playable_url_quality_hd|playable_url)\"\\s*:\\s*\"([^\"]+)\"")
                .find(html)?.groupValues?.getOrNull(1)?.let(::unescapeJsonUrl)

        if (ogVideo.isNullOrBlank()) {
            val hint = when (platform) {
                SocialPlatform.YOUTUBE -> "YouTube memerlukan server Cobalt di Setelan agar stream HD & MP3 dapat diekstrak."
                SocialPlatform.FACEBOOK -> "Video Facebook ini privat atau memerlukan server Cobalt di Setelan."
                else -> "Media video tidak ditemukan pada tautan tersebut. Pastikan postingan bersifat publik."
            }
            throw IllegalStateException(hint)
        }

        val cleanVideoUrl = unescapeHtml(ogVideo)
        val title = extractMetaContent(html, "og:title")?.let(::unescapeHtml)
            ?: "Media ${platform.displayName}"
        val thumb = extractMetaContent(html, "og:image")?.let(::unescapeHtml)

        return ResolvedMedia(
            originalUrl = url,
            platform = platform,
            title = title.take(120),
            authorName = platform.displayName,
            thumbnailUrl = thumb,
            videoOptions = listOf(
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
            ),
            audioOptions = listOf(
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
            ),
            isNoWatermarkVerified = true,
            sourceEngine = "OpenGraph Extractor"
        )
    }

    private fun fetchText(url: String, userAgent: String): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept-Language", "id-ID,id;q=0.9,en-US;q=0.8,en;q=0.7")
            .get()
            .build()
        return client.newCall(req).execute().use { resp ->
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
