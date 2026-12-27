package com.arafeh.downloader

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val DAY = 86_400_000L
private fun clip(n: Int = 1, file: String? = null, until: Long = 0, uri: String? = null, upload: String? = null) =
    Clip("v:%016x".format(n), "Title $n", "YouTube", 64, false, "https://youtu.be/abc?si=me", 5, "video/mp4", "Phone", true, 1000L + n, file = file, until = until, uri = uri, upload = upload)
private fun f(n: Int) = "%032x".format(n)

class ClipsTest {
    @Test fun whatWaitedGoesOnOnlyForTheSamePerson() {
        assertEquals(listOf("v:1" to "ab"), Clips.again(setOf("v:1 ab"), "Ann@example.com", "ann@example.com"))
        assertEquals(emptyList<Pair<String, String>>(), Clips.again(setOf("v:1 ab"), "ann@example.com", "bob@example.com"))
        assertEquals(emptyList<Pair<String, String>>(), Clips.again(setOf("v:1 ab"), null, "bob@example.com"))
    }

    @Test fun `days left in words`() {
        assertEquals(listOf("7 days left", "7 days left", "5 days left", "1 day left", "1 day left", "less than a day left", "less than a day left"),
            listOf(7 * DAY, 7 * DAY - 60_000, 5 * DAY, DAY + DAY / 3, DAY, DAY - 1, 1000).map(::left))
        assertEquals("On this phone", clip(uri = "u").place(0)); assertEquals("From the PC, 5 days left", clip(file = f(1), until = 5 * DAY).copy(phone = false).place(0))
        assertEquals("YouTube, 1:04, audio", clip().copy(audio = true).sub); assertEquals("From the phone, 1 day left", clip(file = f(1), until = DAY).place(0))
    }

    @Test fun `too big to share`() {
        val c = clip(uri = "u").copy(size = 50); val big = c.copy(size = 51)
        assertFalse(c.tooBig(50)); assertTrue(big.tooBig(50)); assertFalse(big.tooBig(0)) // not known yet
        assertFalse(big.copy(upload = f(1)).tooBig(50)); assertFalse(big.copy(file = f(1), until = 9).tooBig(50)); assertFalse(big.copy(uri = null, file = f(1)).tooBig(50)) // shared when the limit was another one
        assertEquals("On this phone, too big to share", big.place(0, true)); assertEquals("On this phone", big.place(0))
    }

    @Test fun `an item goes there and back`() {
        val c = clip(file = f(1), until = 9, uri = "content://mine", upload = f(2)); val text = Clips.write(c, "/9j/")
        val (d, thumb) = Clips.read(c.id, text, c.at)!!
        assertEquals(c.copy(uri = null, upload = null, link = "https://youtu.be/abc"), d); assertArrayEquals(byteArrayOf(-1, -40, -1), thumb)
        assertFalse("content://" in text); assertFalse("si=me" in text)
        assertNull(Clips.read(c.id, Clips.write(c.copy(seconds = null), "x".repeat(30_001)), 0)!!.run { first.seconds ?: second })
    }

    @Test fun `what isn't a shared video is left alone`() {
        val good = Clips.write(clip(file = f(1), until = 9), "")
        assertNull(Clips.read("other", good, 0)); assertNull(Clips.read(clip().id, good.replace("\"video\"", "\"note\""), 0)); assertNull(Clips.read(clip().id, "[", 0))
        assertNull(Clips.read(clip().id, Clips.write(clip(), ""), 0)); assertNull(Clips.read(clip().id, good.replace("video\\/mp4", "text/html").replace("video/mp4", "text/html"), 0))
        assertNull(Clips.read(clip().id, good.replace(f(1), "../../x"), 0))
    }

    @Test fun `only public addresses`() {
        assertEquals("https://www.youtube.com/watch?v=abc", Clips.public("https://www.youtube.com/watch?v=abc&pp=x#t"))
        assertEquals("https://www.instagram.com/reel/C1/", Clips.public("http://www.instagram.com/reel/C1/?igsh=me")); assertEquals("", Clips.public("%%"))
    }

    @Test fun `merging what the others say`() {
        val theirs = clip(file = f(1), until = 10)
        assertEquals(theirs, Clips.merge(null, theirs)); assertEquals("u", Clips.merge(clip(uri = "u"), theirs)!!.uri)
        assertNull(Clips.merge(theirs, null)); assertEquals(clip(uri = "u"), Clips.merge(theirs.copy(uri = "u"), null)) // deleted: only what is here stays
    }

    @Test fun `when it is over`() {
        val c = clip(file = f(1), until = 10)
        assertTrue(c.visible(9)); assertFalse(c.visible(10)); assertTrue(c.copy(uri = "u").visible(10)); assertTrue(clip(uri = "u").visible(10))
        assertFalse(c.over(10 + DAY)); assertTrue(c.over(11 + DAY)); assertFalse(clip(uri = "u").over(99 * DAY)) // a clock that is ahead deletes nothing for the others
    }

    @Test fun `deleted from the gallery, and signed out`() {
        val c = clip(file = f(1), until = 10, uri = "u")
        assertEquals(c.copy(uri = null), Clips.lost(c)); assertNull(Clips.lost(clip(uri = "u", upload = f(3))))
        assertEquals(clip(uri = "u"), Clips.signedOut(c.copy(upload = f(2)))); assertNull(Clips.signedOut(c.copy(uri = null)))
    }
}

class UploadsTest {
    private val rows = LinkedHashMap<String, Clip>(); private val started = ArrayList<String>(); private val deleted = ArrayList<String>(); private val removed = ArrayList<String>()
    private var fail: ((String?) -> Unit)? = null; private var done: ((Long, List<String>) -> Unit)? = null; private var stops = 0; private var ids = 100; private val ends = ArrayList<Boolean>()
    private val up = Uploads(object : Uploads.Files {
        override fun newId() = f(ids++)
        override fun upload(id: String, c: Clip, network: Any?, progress: (Float) -> Unit, failed: (String?) -> Unit, done: (Long, List<String>) -> Unit): () -> Unit { started += id; fail = failed; this@UploadsTest.done = done; return { stops++ } }
        override fun delete(id: String) { deleted += id }
    }, object : Uploads.Rows {
        override fun waiting() = rows.values.firstOrNull { it.upload != null }
        override fun get(id: String) = rows[id]
        override fun put(c: Clip) { rows[c.id] = c }
        override fun shared(c: Clip, removed: List<String>) { rows[c.id] = c; this@UploadsTest.removed += removed }
        override fun moved(c: Clip) {}
    })
    private fun add(n: Int) = clip(n, uri = "u$n", upload = f(n)).also { rows[it.id] = it }
    private fun run() = up.run(null) { ends += it }

    @Test fun `one after the other, each once`() {
        add(1); add(2)
        assertTrue(run()); assertFalse(run()); assertEquals(listOf(f(1)), started)
        done!!(77, listOf(f(9), f(1))); assertEquals(f(1), rows.values.first().file); assertEquals(77, rows.values.first().until); assertEquals(listOf(f(9)), removed)
        done!!(78, emptyList()); assertEquals(listOf(f(1), f(2)), started); assertEquals(listOf(false), ends); assertTrue(rows.values.none { it.upload != null })
        run(); assertEquals(2, started.size)
    }

    @Test fun `after a break it goes on with the same id`() {
        add(1); run(); fail!!("offline"); assertEquals(listOf(true), ends)
        run(); up.stop(); assertEquals(1, ends.size); done!!(5, emptyList()); assertNull(rows.values.first().file) // too late: nobody waits for it
        run(); assertEquals(listOf(f(1), f(1), f(1)), started)
    }

    @Test fun `a new id once, then never again`() {
        add(1); run(); fail!!("changed"); assertEquals(f(100), started.last()); fail!!("changed")
        assertNull(rows.values.first().upload); assertEquals(2, started.size); assertEquals(listOf(false), ends)
    }

    @Test fun `what can't be sent doesn't hold up the others`() {
        add(1); add(2); run(); fail!!("file-too-big"); assertEquals(f(2), started.last()); fail!!("signed-out"); assertEquals(listOf(false), ends); assertEquals(f(2), rows.values.last().upload)
    }

    @Test fun `too big is not tried again`() {
        add(1); run(); fail!!("file-too-big"); assertNull(rows.values.first().upload); assertEquals(listOf(false), ends); run(); assertEquals(listOf(f(1)), started); assertTrue(rows.values.first().copy(size = 51).tooBig(50))
    }

    @Test fun `stop sharing while it is being sent`() {
        add(1); add(2); run(); val late = done!!; up.drop(clip(1).id); late(5, emptyList())
        assertEquals(listOf(f(1)), deleted); assertNull(rows.values.first().file); assertEquals(f(2), up.now!!.upload)
        up.drop(clip(2).id); assertEquals(listOf(false), ends)
    }
}
