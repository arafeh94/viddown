package com.arafeh.downloader

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

enum class State { LOOKING, READY, REFUSED, WAITING, RUNNING, SAVED, FAILED, CANCELLED }

/** One line in a panel. Only the main thread changes it. */
class Row(val link: Link) {
    var state = State.LOOKING
    var video: Video? = null
    var problem: Problem? = null
    var ticked = true
    var done = 0f // 0..1
    var saved: Uri? = null
    var clip: String? = null // its row in the list
    var job = Job()
    val over get() = state == State.SAVED || state == State.FAILED || state == State.CANCELLED
}

/** What one panel shows: the links it was opened with, and the choice for them. */
class Session(val id: Int, var rows: List<Row>) {
    var audio = false
    var tier = 0
    var playlist = false
    var started = false
    val chosen get() = rows.filter { it.ticked && it.state != State.REFUSED && it.state != State.LOOKING }
    val finished get() = started && rows.all { it.over }
    fun choice(r: Row) = r.video?.let { v -> if (audio) v.audio else if (tier == Media.LARGER) v.larger ?: v.byTier.firstOrNull() else v.byTier.getOrNull(tier) }
}

/** Looks links up and downloads them, two at a time each. The panel, the service and the notifications show what is here. */
@SuppressLint("StaticFieldLeak") // the application context
object Downloads {
    private lateinit var app: Context
    private val main = Handler(Looper.getMainLooper())
    private val lookers = Executors.newFixedThreadPool(2)
    private val workers = Executors.newFixedThreadPool(2)
    private val sessions = LinkedHashMap<Int, Session>()
    private var last = 0
    val listeners = LinkedHashSet<() -> Unit>()
    val all: Collection<Session> get() = sessions.values
    val busy get() = sessions.values.any { it.started && !it.finished }

    fun start(context: Context) {
        app = context.applicationContext
        // Left over from a download that was cut off.
        lookers.execute { app.cacheDir.listFiles()?.filter { it.name.startsWith("job-") || it.name.startsWith("tmp") }?.forEach { it.deleteRecursively() } }
    }

    fun session(id: Int) = sessions[id]

    fun open(links: List<Link>): Session {
        val s = Session(++last, links.map { Row(it) })
        sessions[s.id] = s
        s.rows.forEach { look(s, it) }
        return s
    }

    /** The panel was closed: what is only being looked at goes, downloads go on. */
    fun close(s: Session) {
        if (s.started && !s.finished) return
        s.rows.forEach { it.job.cancel() }
        sessions.remove(s.id)
    }

    fun retry(s: Session, r: Row) {
        r.job = Job(); r.problem = null; r.done = 0f
        if (s.started) queue(s, r) else look(s, r)
        changed()
    }

    fun download(s: Session) {
        s.rows = s.chosen
        s.started = true
        s.rows.forEach { queue(s, it) }
        changed()
    }

    fun cancel(r: Row) {
        if (r.over) return
        r.job.cancel(); r.state = State.CANCELLED
        changed()
    }

    fun cancel(s: Session) = s.rows.forEach { cancel(it) }

    fun changed() { listeners.toList().forEach { it() } }

    private fun post(job: Job, what: () -> Unit) { main.post { if (!job.cancelled) { what(); changed() } } }

    private fun look(s: Session, r: Row) {
        r.state = State.LOOKING
        val job = r.job
        lookers.execute {
            if (job.cancelled) return@execute
            val dir = File(app.cacheDir, "job-${System.nanoTime()}").apply { mkdirs() }
            try {
                Engine.prepare(app)
                val out = ask(r.link, dir, listOf("-J", "--flat-playlist", "--no-playlist", "--playlist-items", ":500"), r.link.url, job)
                val found = if (out.exit == 0) Media.read(out.text, r.link) else null
                if (found == null || found.videos.isEmpty()) {
                    val why = if (found != null) Problem.NO_VIDEO else problem(out.error, r.link)
                    return@execute post(job) { r.state = State.REFUSED; r.problem = why }
                }
                found.videos.forEach { v -> (v.byTier + listOfNotNull(v.larger, v.audio)).distinctBy { it.formats }.filter { it.bytes == null }.forEach { it.bytes = measure(it.parts, v.seconds) } }
                post(job) {
                    val rows = found.videos.map { v -> Row(v.link).apply { video = v; state = State.READY; ticked = !found.playlist } }
                    s.playlist = s.playlist || found.playlist
                    // A post and one of its own videos, or two playlists, can hold the same one.
                    s.rows = s.rows.flatMap { if (it === r) rows else listOf(it) }.distinctBy { if (it.video?.index == null) it.link.key else it }
                }
            } catch (e: Exception) {
                note("look", e)
                post(job) { r.state = State.REFUSED; r.problem = if ("ENOSPC" in e.toString()) Problem.FULL else Problem.CHANGED }
            } finally {
                dir.deleteRecursively()
            }
        }
    }

    private fun queue(s: Session, r: Row) {
        r.state = State.WAITING
        val job = r.job; val audio = s.audio; val tier = s.tier; val choice = s.choice(r); val v = r.video!!
        DownloadService.start(app)
        workers.execute {
            if (job.cancelled) return@execute
            post(job) { r.state = State.RUNNING }
            val dir = File(app.cacheDir, "job-${System.nanoTime()}").apply { mkdirs() }
            try {
                Engine.prepare(app)
                val want = listOf("--newline", "--no-playlist", "--no-mtime", "-o", File(dir, "media.%(ext)s").path,
                    "--progress-template", "download:@%(info.format_id)s|%(progress.downloaded_bytes)s|%(progress.total_bytes,progress.total_bytes_estimate)s") +
                    if (audio) listOf("-x", "--audio-format", "m4a") else listOf("--merge-output-format", "mp4", "--remux-video", "mp4")
                val meter = Meter(choice?.bytes)
                var shown = 0L
                val onLine = { l: String ->
                    val now = System.currentTimeMillis()
                    meter.read(l)?.let { d -> if (now - shown > 200) { shown = now; post(job) { r.done = d } } }
                    Unit
                }
                var out: Output? = null
                if (v.info != null && choice != null) { // what the panel already looked up, so nothing is asked twice
                    val info = File(dir, "info.json").apply { writeText(v.info.toString()) }
                    out = Engine.run(app, want + listOf("-f", choice.formats, "--load-info-json", info.path), null, job, onLine)
                    if (out.exit != 0 && !job.cancelled) note("saved info", out.error)
                }
                if ((out == null || out.exit != 0) && !job.cancelled && !(out != null && Problem.certain(out.error))) {
                    val formats = if (audio) listOf("-f", "ba[acodec^=mp4a]/ba/b") else listOf("-f", "bv*+ba/b", "-S", (if (tier == Media.LARGER) "res" else "res:${Media.TIERS[tier].second}") + ",vcodec:h264,acodec:aac")
                    out = ask(r.link, dir, want + formats + if (v.index != null) listOf("--playlist-items", "${v.index}") else emptyList(), r.link.url, job, onLine)
                }
                if (job.cancelled) return@execute
                val file = dir.listFiles().orEmpty().filter { it.name.startsWith("media.") && it.extension in setOf("mp4", "m4a", "mkv", "webm", "mov", "mp3") }.maxByOrNull { it.length() }
                if (out!!.exit != 0 || file == null) { val why = problem(out.error, r.link); return@execute post(job) { r.state = State.FAILED; r.problem = why } }
                val type = Clips.type(file.extension); val size = file.length()
                val uri = save(file, v.title, audio, type)
                main.post {
                    if (job.cancelled) lookers.execute { app.contentResolver.delete(uri, null, null) }
                    else {
                        r.saved = uri; r.done = 1f; r.state = State.SAVED; changed()
                        lookers.execute { Library.saved(v, uri, size, type, audio) { r.clip = it; changed() } }
                    }
                }
            } catch (e: Exception) {
                note("download", e)
                post(job) { r.state = State.FAILED; r.problem = if (e is IOException && "ENOSPC" in e.toString()) Problem.FULL else Problem.CHANGED }
            } finally {
                dir.deleteRecursively()
            }
        }
    }

    /** One question to the site. YouTube is first asked the way that needs no long calculation, which saves about 15 seconds. */
    private fun ask(link: Link, dir: File, options: List<String>, url: String, job: Job, onLine: (String) -> Unit = {}): Output {
        val cookies = if (link.site == Site.INSTAGRAM) Instagram.copyTo(app, dir)?.let { listOf("--cookies", it.path) }.orEmpty() else emptyList()
        if (link.site == Site.YOUTUBE && "/playlist" !in url) {
            val out = Engine.run(app, listOf("--extractor-args", "youtube:player_client=visionos") + options, url, job, onLine)
            if (out.exit == 0 || job.cancelled || Problem.certain(out.error)) return out
            note("quick way", out.error)
        }
        return Engine.run(app, cookies + options, url, job, onLine).also { if (it.exit != 0 && !job.cancelled) note("yt-dlp", it.error) }
    }

    private fun problem(error: String, link: Link) = Problem.of(error, link.site, Instagram.signedIn(app))
    private fun note(what: String, why: Any) { if (BuildConfig.DEBUG) Log.w("Downloader", "$what: $why") }

    private fun measure(parts: List<JSONObject>, seconds: Int?): Long? {
        if (parts.isEmpty()) return null
        return parts.sumOf { f -> Media.bytes(f, seconds) ?: length(f) ?: return null }
    }

    private fun length(f: JSONObject): Long? = runCatching {
        val url = URL(f.getString("url"))
        if (url.protocol != "https" || f.optString("protocol") != "https") return null
        val c = url.openConnection() as HttpURLConnection
        c.requestMethod = "HEAD"; c.connectTimeout = 5_000; c.readTimeout = 5_000
        f.optJSONObject("http_headers")?.let { h -> h.keys().forEach { c.setRequestProperty(it, h.getString(it)) } }
        try { c.contentLengthLong.takeIf { c.responseCode == 200 && it > 0 } } finally { c.disconnect() }
    }.getOrNull()

    fun save(file: File, title: String, audio: Boolean, type: String): Uri {
        val home = if (audio) MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) else MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val r = app.contentResolver
        val uri = r.insert(home, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "${fileName(title)}.${Clips.extension(type)}")
            put(MediaStore.MediaColumns.TITLE, title)
            put(MediaStore.MediaColumns.MIME_TYPE, type)
            put(MediaStore.MediaColumns.RELATIVE_PATH, (if (audio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES) + "/VidDown")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }) ?: throw IOException("The gallery took no file")
        try {
            r.openOutputStream(uri)!!.use { o -> file.inputStream().use { it.copyTo(o) } }
            r.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            r.delete(uri, null, null)
            throw e
        }
        return uri
    }
}

/** Adds up the progress of picture and sound, which yt-dlp downloads one after the other. */
class Meter(private val expected: Long?) {
    private val got = LinkedHashMap<String, Long>()
    private val totals = HashMap<String, Long>()

    fun read(line: String): Float? {
        if (!line.startsWith("@")) return null
        val (id, now, total) = line.drop(1).split('|').takeIf { it.size == 3 } ?: return null
        got[id] = now.toDoubleOrNull()?.toLong() ?: return null
        total.toDoubleOrNull()?.let { totals[id] = it.toLong() }
        val whole = maxOf(expected ?: 0, totals.values.sum())
        return if (whole <= 0) 0f else (got.values.sum().toFloat() / whole).coerceIn(0f, 0.99f)
    }
}
