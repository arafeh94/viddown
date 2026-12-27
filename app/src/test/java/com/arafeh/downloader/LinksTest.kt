package com.arafeh.downloader

import org.junit.Assert.assertEquals
import org.junit.Test

/** The same cases as ClipVault's VideoLinksTest. */
class LinksTest {
    private fun find(s: String) = Links.find(s).map { it.url }

    @Test fun `knows the video links of the three sites`() {
        for (l in listOf("youtu.be/dQw4w9WgXcQ", "youtu.be/dQw4w9WgXcQ?si=abc&t=5", "youtube.com/watch?v=dQw4w9WgXcQ", "www.youtube.com/watch?app=desktop&v=dQw4w9WgXcQ", "m.youtube.com/watch?v=a-b_c", "music.youtube.com/watch?v=abc&list=x",
            "youtube.com/shorts/abc", "youtube.com/live/abc?feature=share", "www.youtube.com/playlist?list=PL12", "vm.tiktok.com/ZMh4kQ2/", "vt.tiktok.com/ZSab", "tiktok.com/t/ZTab/", "www.tiktok.com/@some.one_1/video/7123456789?_t=1&_r=1",
            "instagram.com/reel/C1_a-b/", "www.instagram.com/reels/C1/", "instagram.com/p/C1/?igsh=xyz", "instagram.com/tv/C1", "instagram.com/some.one/reel/C1/", "instagram.com/some.one/p/C1/", "instagram.com/share/abc", "instagram.com/share/reel/abc/", "YouTube.com/watch?v=abc"))
            for (s in listOf("https://", "http://", "HTTPS://")) assertEquals(listOf(s + l), find(s + l))
    }

    @Test fun `other links and hosts that only look alike are none`() {
        for (l in listOf("https://youtube.com.evil.example/watch?v=abc", "https://notyoutube.com/watch?v=abc", "https://youtube.com@evil.example/watch?v=abc", "https://evil.example/?u=https://youtube.com/watch?v=abc", "https://evil.example/youtu.be/abc", "https://youtube.com:pw@evil.example/shorts/a",
            "https://xinstagram.com/p/C1", "https://tiktok.com.evil.example/t/a", "https://a.vm.tiktok.com/abc", "https://m.tiktok.com/@a/video/12", "ftp://youtu.be/abc", "javascript://youtu.be/abc", "youtu.be/abc",
            "https://youtube.com", "https://www.youtube.com/", "https://youtube.com/@someone", "https://youtube.com/watch", "https://youtube.com/watch?v=", "https://youtube.com/watch?list=x", "https://youtube.com/results?search_query=a", "https://youtu.be/", "https://youtube.com/shorts/",
            "https://tiktok.com/@name", "https://www.tiktok.com/", "https://vm.tiktok.com/", "https://tiktok.com/@name/live", "https://instagram.com/", "https://instagram.com/name/", "https://instagram.com/name/reels/", "https://instagram.com/reels/", "https://instagram.com/p/", "https://instagram.com/share/reel/", "https://instagram.com/stories/name/123/",
            "just words", "--exec=reboot", "")) assertEquals(l, emptyList<String>(), find(l))
    }

    @Test fun `links are found inside words`() {
        assertEquals(listOf("https://youtu.be/abc", "https://vm.tiktok.com/ZM1/", "https://instagram.com/p/C1"), find("Look (https://youtu.be/abc), then https://vm.tiktok.com/ZM1/!\nhttps://example.com/a and https://instagram.com/p/C1."))
        assertEquals(listOf("https://youtu.be/abc"), find("\u0634\u0627\u0647\u062F https://youtu.be/abc\u060C \u0627\u0644\u0622\u0646"))
        assertEquals(listOf("https://youtu.be/abc"), find("<https://youtu.be/abc> \"https://youtu.be/abc\""))
        assertEquals(50, find((1..60).joinToString("\n") { "https://youtu.be/$it" }).size)
    }

    @Test fun `the same video counts once`() {
        fun count(vararg l: String) = find(l.joinToString(" ") { "https://$it" }).size
        assertEquals(1, count("youtu.be/abc?si=1", "youtu.be/abc?si=2&utm_source=x", "www.youtube.com/watch?v=abc&feature=shared", "youtube.com/shorts/abc", "m.youtube.com/watch?v=abc"))
        assertEquals(1, count("www.tiktok.com/@a/video/12?_t=1&_r=1", "tiktok.com/@a/video/12"))
        assertEquals(1, count("instagram.com/reel/C1/?igsh=1", "www.instagram.com/some.one/reel/C1", "instagram.com/p/C1/"))
        assertEquals(1, count("vm.tiktok.com/ZM1/", "vm.tiktok.com/ZM1?utm_medium=x"))
        assertEquals(2, count("youtu.be/abc", "youtu.be/ABC"))
        assertEquals(2, count("youtube.com/watch?v=abc", "youtube.com/playlist?list=abc"))
    }
}
