package com.arafeh.downloader

import org.json.JSONException
import org.json.JSONObject
import java.net.URI
import java.util.Base64

/** One row of the list. [file] and [until] while it is on the person's devices, [uri] while it is on this phone, [upload] while it still has to be sent. */
data class Clip(
    val id: String, val title: String, val site: String, val seconds: Int?, val audio: Boolean, val link: String, val size: Long, val type: String,
    val from: String, val phone: Boolean, val made: Long, val at: Long = made, val file: String? = null, val until: Long = 0, val uri: String? = null, val upload: String? = null) {
    val here get() = uri != null
    fun shared(now: Long) = file != null && until > now
    /** Over by this phone's clock, which may be ahead, so the row only hides. A day later it is over everywhere. */
    fun visible(now: Long) = here || shared(now)
    fun over(now: Long) = file != null && until + 86_400_000L < now
    val sub get() = listOfNotNull(site, seconds?.let(::clock), "audio".takeIf { audio }).joinToString(", ")
    /** Stays on this phone: the server takes nothing over [limit]. */
    fun tooBig(limit: Long) = here && file == null && upload == null && over(size, limit)
    fun place(now: Long, tooBig: Boolean = false) = if (here) "On this phone" + (if (tooBig) ", too big to share" else "") else "From the ${if (phone) "phone" else "PC"}, ${left(until - now)}"
}

/** [limit] 0 is not known yet. */
fun over(size: Long, limit: Long) = limit > 0 && size > limit
fun left(ms: Long): String { val day = 86_400_000L; val n = (ms + day / 2) / day; return if (ms < day) "less than a day left" else if (n == 1L) "1 day left" else "$n days left" }

/** What the devices of a person tell each other about a video, and what a row becomes when they do. The Windows app has the same rules. */
object Clips {
    /** Row and upload id of what waited ("row upload") when [was] signed out, if [now] is the same person. */
    fun again(waited: Set<String>, was: String?, now: String) = if (was == null || !was.equals(now, true)) emptyList() else waited.map { it.substringBefore(' ') to it.substringAfter(' ') }

    const val DAYS = 7
    const val THUMB = 30_000 // letters
    private val ID = Regex("v:[0-9a-f]{16}"); private val FILE = Regex("[0-9a-f]{32}")

    fun write(c: Clip, thumb: String): String = JSONObject().put("kind", "video").put("title", c.title.take(200)).put("site", c.site).put("seconds", c.seconds ?: JSONObject.NULL)
        .put("audio", c.audio).put("link", public(c.link)).put("size", c.size).put("type", c.type).put("from", c.from.take(60)).put("phone", c.phone).put("made", c.made)
        .put("thumb", if (thumb.length <= THUMB) thumb else "").put("file", c.file).put("until", c.until).toString()

    /** Null for what isn't a video that can be fetched: it is left alone. */
    fun read(id: String, text: String, at: Long): Pair<Clip, ByteArray?>? = try {
        val j = JSONObject(text); val file = j.optString("file"); val type = j.optString("type"); val title = j.optString("title").trim().take(200)
        if (!ID.matches(id) || j.optString("kind") != "video" || !FILE.matches(file) || title.isEmpty() || extension(type) == null) null
        else Clip(id, title, j.optString("site").take(40), j.optInt("seconds").takeIf { it > 0 }, j.optBoolean("audio"), j.optString("link"), j.optLong("size"), type, j.optString("from").take(60), j.optBoolean("phone"),
            j.getLong("made"), at, file, j.getLong("until")) to j.optString("thumb").takeIf { it.isNotEmpty() && it.length <= THUMB }?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
    } catch (_: JSONException) { null }

    /** What this phone's row becomes with what the others say; null [theirs] is a deleted one. A null result has no row. */
    fun merge(here: Clip?, theirs: Clip?): Clip? = if (theirs == null) here?.takeIf { it.here }?.copy(file = null, until = 0) else theirs.copy(uri = here?.uri)

    /** The file isn't in the gallery any more. */
    fun lost(c: Clip): Clip? = if (c.file != null) c.copy(uri = null, upload = null) else null
    /** Nobody is signed in now: only what is on this phone stays, and it belongs to no account. */
    fun signedOut(c: Clip): Clip? = if (c.here) c.copy(file = null, until = 0, upload = null) else null

    /** An address as anybody can type it: what sites add to say who shared it is left out. */
    fun public(link: String): String = try {
        val u = URI(link); val keep = u.rawQuery.orEmpty().split('&').filter { it.startsWith("v=") || it.startsWith("list=") }
        "https://${u.host}${u.rawPath}" + if (keep.isEmpty()) "" else "?" + keep.joinToString("&")
    } catch (_: Exception) { "" }

    private val types = mapOf("video/mp4" to "mp4", "audio/mp4" to "m4a", "audio/mpeg" to "mp3", "video/webm" to "webm", "video/x-matroska" to "mkv", "video/quicktime" to "mov")
    fun extension(type: String) = types[type]
    fun type(extension: String) = types.entries.firstOrNull { it.value == extension }?.key ?: "video/mp4"
}
