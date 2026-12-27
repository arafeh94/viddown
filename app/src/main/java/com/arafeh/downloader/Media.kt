package com.arafeh.downloader

import org.json.JSONObject
import java.util.Locale

/** One size to choose. [formats] are yt-dlp's names for its parts, [parts] what is needed to ask for a size that isn't known. */
class Choice(val side: Int?, val formats: String, val parts: List<JSONObject>, var bytes: Long?)

/** What yt-dlp says about one video. [info] is null for a video in a playlist, which is only looked at when it is downloaded. */
class Video(val link: Link, val title: String, val seconds: Int?, val thumb: String?, val info: JSONObject?, val index: Int?, val byTier: List<Choice>, val audio: Choice?, val larger: Choice? = null) {
    /** Without the sizes that are the same because the video has no better one. */
    val choices: List<Pair<Int, Choice>> = listOfNotNull(larger?.let { Media.LARGER to it }) + byTier.withIndex().distinctBy { it.value.formats }.map { it.index to it.value }
    val sub get() = listOfNotNull(link.site.label, seconds?.let(::clock)).joinToString(", ")
}

object Media {
    /** More than 1080p can be a gigabyte or more, so it has its own row and is never chosen for the person. */
    const val LARGER = -1
    val TIERS = listOf("Best" to 1080, "Medium" to 720, "Small" to 480)

    fun name(tier: Int, side: Int?) = (if (tier != LARGER) TIERS[tier].first else if ((side ?: 0) >= 2160) "4K" else "Large") + (side?.let { ", ${it}p" } ?: "")

    class Found(val videos: List<Video>, val playlist: Boolean)

    fun read(json: String, link: Link): Found {
        val j = JSONObject(json)
        val entries = j.optJSONArray("entries") ?: return Found(listOfNotNull(video(j, link, null, null)), false)
        val all = (0 until entries.length()).mapNotNull { entries.optJSONObject(it) }
        if (all.any { it.optString("_type") == "url" }) return Found(all.mapNotNull { e ->
            val to = Links.read(e.optString("url")) ?: return@mapNotNull null
            val title = e.text("title") ?: return@mapNotNull null
            if (title == "[Private video]" || title == "[Deleted video]") null else Video(to, title, e.seconds(), thumb(e), null, null, emptyList(), null)
        }.distinctBy { it.link.key }, true)
        return Found(all.mapIndexedNotNull { i, e -> video(e, link, e.optInt("playlist_index", i + 1), if (all.size > 1) i + 1 else null) }, false)
    }

    private fun video(j: JSONObject, link: Link, index: Int?, number: Int?): Video? {
        val list = j.optJSONArray("formats") ?: return null
        val formats = (0 until list.length()).map { list.getJSONObject(it) }.filter { it.text("url") != null && it.optString("ext") != "mhtml" && !it.optBoolean("has_drm") }
        val sounds = formats.filter { it.optString("vcodec") == "none" && it.text("acodec").let { a -> a != null && a != "none" } }
        val sound = if (link.site == Site.TIKTOK) null else sounds.maxWithOrNull(compareBy( // on TikTok that is the song, not what is heard
            { it.optInt("language_preference", 0) }, { it.optString("acodec").startsWith("mp4a") }, { it.optInt("audio_channels", 2) <= 2 }, { !it.optString("format_id").contains("drc") }, { it.optDouble("tbr", 0.0) }))
        val seen = formats.filter { it.optString("vcodec") != "none" }
        val moving = seen.filter { !it.optString("format_id").endsWith("-sr") }.ifEmpty { seen } // "-sr" was made larger afterwards
        if (moving.isEmpty()) return null
        val sized = moving.filter { side(it) != null }.ifEmpty { moving.takeLast(1) }
        val sides = sized.mapNotNull { side(it) }.distinct().sorted()
        val seconds = j.seconds()
        fun choice(side: Int?): Choice {
            val best = sized.filter { side(it) == side }.maxWith(compareBy(
                { it.optInt("preference", 0) }, { it.optString("dynamic_range", "SDR") == "SDR" }, { codec(it.optString("vcodec")) }, { it.optString("protocol") == "https" }, { it.optDouble("tbr", 0.0) }))
            val parts = if (best.optString("acodec") == "none" && sound != null) listOf(best, sound) else listOf(best)
            return choice(side, parts, seconds)
        }
        val tiers = TIERS.map { (_, most) -> choice(sides.lastOrNull { it <= most } ?: sides.firstOrNull()) }
        val larger = sides.lastOrNull()?.takeIf { it > 1080 }?.let { choice(it) }?.takeIf { it.formats != tiers[0].formats }
        val audio = sound?.let { choice(null, listOf(it), seconds) }
            ?: moving.filter { it.optString("acodec") != "none" }.minByOrNull { bytes(it, seconds) ?: Long.MAX_VALUE }?.let { Choice(null, it.getString("format_id"), emptyList(), null) }
        val said = j.text("description")?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()
        val given = j.text("title")
        val title = if (said != null && (given == null || given.startsWith("Video by ") || given.startsWith("TikTok video #"))) said
            else if (given == null || given.startsWith("TikTok video #")) j.text("uploader")?.let { "${link.site.label} by $it" } ?: link.site.label else given
        return Video(link, if (number == null) title else "$number. $title", seconds, thumb(j), j, index, tiers, audio, larger)
    }

    private fun choice(side: Int?, parts: List<JSONObject>, seconds: Int?): Choice {
        val sizes = parts.map { bytes(it, seconds) }
        return Choice(side, parts.joinToString("+") { it.getString("format_id") }, parts, if (null in sizes) null else sizes.sumOf { it!! })
    }

    fun bytes(f: JSONObject, seconds: Int?): Long? = listOf("filesize", "filesize_approx").firstNotNullOfOrNull { f.optLong(it).takeIf { n -> n > 0 } }
        ?: if (seconds != null && f.optDouble("tbr", 0.0) > 0) (f.getDouble("tbr") * seconds * 125).toLong() else null

    // Every phone plays H.264; the others only save space.
    private fun codec(c: String) = when { c.startsWith("avc") || c.startsWith("h264") -> 3; c.startsWith("h265") || c.startsWith("hev") || c.startsWith("hvc") -> 2; c.startsWith("vp") -> 1; else -> 0 }
    private fun side(f: JSONObject): Int? { val w = f.optInt("width"); val h = f.optInt("height"); return if (w > 0 && h > 0) minOf(w, h) else h.takeIf { it > 0 } }
    private fun thumb(j: JSONObject) = j.text("thumbnail") ?: j.optJSONArray("thumbnails")?.let { it.optJSONObject(it.length() - 1)?.text("url") }
    private fun JSONObject.text(k: String) = if (isNull(k)) null else optString(k).ifBlank { null }
    private fun JSONObject.seconds() = optDouble("duration", 0.0).toInt().takeIf { it > 0 }
}

fun clock(s: Int): String = if (s >= 3600) "%d:%02d:%02d".format(Locale.US, s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(Locale.US, s / 60, s % 60)

fun size(bytes: Long): String = when {
    bytes >= 1_000_000_000 -> "%.1f GB".format(Locale.US, bytes / 1e9)
    bytes >= 1_000_000 -> "${Math.round(bytes / 1e6)} MB"
    else -> "%.1f MB".format(Locale.US, maxOf(bytes / 1e6, 0.1))
}

/** A title as a file name that every phone and computer takes. */
fun fileName(title: String): String {
    val t = title.map { if (it in "\\/:*?\"<>|" || it.isISOControl()) ' ' else it }.joinToString("").replace(Regex("\\s+"), " ").trim(' ', '.')
    var cut = t.take(80)
    if (cut.isNotEmpty() && cut.last().isHighSurrogate()) cut = cut.dropLast(1)
    return cut.trim(' ', '.').ifEmpty { "Video" }
}
