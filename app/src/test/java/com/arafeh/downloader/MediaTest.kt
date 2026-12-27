package com.arafeh.downloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaTest {
    private val yt = Links.read("https://youtu.be/abc")!!
    private val ig = Links.read("https://instagram.com/p/C1")!!
    private fun f(id: String, side: Int, v: String, a: String, mb: Int) = """{"format_id":"$id","url":"https://x/$id","ext":"mp4","width":${side * 16 / 9},"height":$side,"vcodec":"$v","acodec":"$a","filesize":${mb * 1_000_000},"tbr":$mb,"protocol":"https"}"""
    private val sound = """{"format_id":"140","url":"https://x/a","ext":"m4a","vcodec":"none","acodec":"mp4a.40.2","filesize":1000000,"tbr":128}"""

    @Test fun `three sizes, the closest below for a missing one, and H264 first`() {
        val v = Media.read("""{"title":"A","duration":64.4,"formats":[$sound,${f("v1080", 1080, "vp9", "none", 9)},${f("h1080", 1080, "avc1", "none", 17)},${f("h640", 640, "avc1", "none", 8)},${f("h360", 360, "avc1", "none", 3)}]}""", yt).videos.single()
        assertEquals(listOf("h1080+140", "h640+140", "h360+140"), v.choices.map { it.second.formats })
        assertEquals(listOf(18_000_000L, 9_000_000L, 4_000_000L), v.choices.map { it.second.bytes })
        assertEquals("140", v.audio!!.formats); assertEquals("YouTube, 1:04", v.sub)
    }

    @Test fun `more than 1080p has its own row and is not the best`() {
        val v = Media.read("""{"title":"A","formats":[$sound,${f("k4", 2160, "vp9", "none", 1500)},${f("h1080", 1080, "avc1", "none", 17)},${f("h480", 480, "avc1", "none", 4)}]}""", yt).videos.single()
        assertEquals(listOf(Media.LARGER to "k4+140", 0 to "h1080+140", 1 to "h480+140"), v.choices.map { it.first to it.second.formats })
        assertEquals("4K, 2160p", Media.name(Media.LARGER, 2160)); assertEquals("h1080+140", v.byTier[0].formats)
    }

    @Test fun `a small video has one size, also for medium and small`() {
        val v = Media.read("""{"title":"A","formats":[${f("b", 240, "avc1", "mp4a", 2)}]}""", yt).videos.single()
        assertEquals(1, v.choices.size); assertEquals(3, v.byTier.size); assertEquals("b", v.byTier[2].formats)
    }

    @Test fun `slides and playlists`() {
        val slide = """{"title":"Video by x","description":"Hello\nmore","playlist_index":%d,"formats":[${f("b", 640, "avc1", "none", 2)}]}"""
        val post = Media.read("""{"_type":"playlist","entries":[${slide.format(1)},null,${slide.format(3)}]}""", ig)
        assertEquals(listOf(1, 3), post.videos.map { it.index }); assertEquals(false, post.playlist); assertEquals("1. Hello", post.videos[0].title)
        val list = Media.read("""{"_type":"playlist","entries":[{"_type":"url","url":"https://www.youtube.com/watch?v=a","title":"One","duration":592},{"_type":"url","url":"https://evil.example/","title":"Two"}]}""", yt)
        assertTrue(list.playlist); assertEquals("One", list.videos.single().title); assertNull(list.videos.single().info)
    }

    @Test fun `errors in plain words`() {
        fun p(s: String, site: Site = Site.YOUTUBE, signedIn: Boolean = false) = Problem.of("WARNING: private\nERROR: $s", site, signedIn)
        assertEquals(Problem.OFFLINE, p("Unable to download API page: Failed to resolve 'www.youtube.com' (caused by ...)"))
        assertEquals(Problem.GONE, p("[youtube] x: Private video. Sign in if you've been granted access to this video"))
        assertEquals(Problem.GONE, p("Your IP address is blocked from accessing this post", Site.TIKTOK))
        assertEquals(Problem.REFUSED, p("Sign in to confirm you\u2019re not a bot. Use --cookies"))
        assertEquals(Problem.SIGN_IN, p("Instagram sent an empty media response. Use --cookies", Site.INSTAGRAM))
        assertEquals(Problem.GONE, p("Instagram sent an empty media response. Use --cookies", Site.INSTAGRAM, true))
        assertEquals(Problem.CHANGED, p("Unable to extract player version"))
    }

    @Test fun `progress, sizes, names and versions`() {
        val m = Meter(100); assertEquals(0.4f, m.read("@v|40|80")!!, 0.001f); m.read("@v|80|80"); assertEquals(0.9f, m.read("@a|10|20")!!, 0.001f); assertNull(m.read("[Merger]"))
        assertEquals(listOf("18 MB", "0.6 MB", "1.5 GB"), listOf(18_200_000L, 600_000L, 1_470_000_000L).map(::size)); assertEquals("1:02:03", clock(3723))
        assertEquals("a b", fileName(" a/\n:b. ")); assertEquals("Video", fileName("???"))
        assertTrue(Engine.newer("2026.12.12", "2026.11.04.232659")); assertTrue(!Engine.newer("2026.12.12", "2026.12.12"))
    }
}
