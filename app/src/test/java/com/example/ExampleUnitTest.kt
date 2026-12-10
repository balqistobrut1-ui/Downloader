package com.example

import com.example.data.model.SocialPlatform
import com.example.data.model.formatBytes
import com.example.data.model.formatDuration
import com.example.data.network.MediaResolver
import org.junit.Assert.assertEquals
import org.junit.Test

class ExampleUnitTest {
    @Test
    fun extractFirstUrl_extractsFromSharedCaption() {
        val raw = "Lihat video keren ini! https://vt.tiktok.com/ZS12345/ #fyp"
        assertEquals("https://vt.tiktok.com/ZS12345/", MediaResolver.extractFirstUrl(raw))
    }

    @Test
    fun detectPlatform_identifiesSupportedPlatforms() {
        assertEquals(SocialPlatform.TIKTOK, MediaResolver.detectPlatform("https://www.tiktok.com/@user/video/123"))
        assertEquals(SocialPlatform.INSTAGRAM, MediaResolver.detectPlatform("https://www.instagram.com/reel/AbCdEf/"))
        assertEquals(SocialPlatform.PINTEREST, MediaResolver.detectPlatform("https://pin.it/3xYzAbC"))
        assertEquals(SocialPlatform.PINTEREST, MediaResolver.detectPlatform("https://id.pinterest.com/pin/123456789/"))
        assertEquals(SocialPlatform.BSTATION, MediaResolver.detectPlatform("https://www.bilibili.tv/id/video/4791234567"))
        assertEquals(SocialPlatform.BSTATION, MediaResolver.detectPlatform("https://www.bilibili.com/video/BV1xx411c7mD/"))
        assertEquals(SocialPlatform.BSTATION, MediaResolver.detectPlatform("https://b23.tv/abc123"))
        assertEquals(SocialPlatform.X_TWITTER, MediaResolver.detectPlatform("https://x.com/user/status/123456"))
        assertEquals(SocialPlatform.REDDIT, MediaResolver.detectPlatform("https://www.reddit.com/r/videos/comments/abc/test/"))
        assertEquals(SocialPlatform.DIRECT_MEDIA, MediaResolver.detectPlatform("https://cdn.example.com/clip.mp4"))
        assertEquals(SocialPlatform.DIRECT_MEDIA, MediaResolver.detectPlatform("https://cdn.example.com/photo.jpg"))
        assertEquals(SocialPlatform.DIRECT_MEDIA, MediaResolver.detectPlatform("https://cdn.example.com/anim.gif"))
    }

    @Test
    fun formattingHelpers_returnCleanReadableStrings() {
        assertEquals("01:05", formatDuration(65))
        assertEquals("2.0 MB", formatBytes(2L * 1024L * 1024L))
    }
}
