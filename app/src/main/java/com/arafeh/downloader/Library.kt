package com.arafeh.downloader

import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import android.util.LruCache
import android.util.Size
import com.arafeh.myapps.sdk.Cloud
import com.arafeh.myapps.sdk.CloudChange
import com.arafeh.myapps.sdk.CloudListener
import com.arafeh.myapps.sdk.CloudSource
import com.arafeh.myapps.sdk.CloudSpace
import com.arafeh.myapps.sdk.CloudStatus
import com.arafeh.myapps.sdk.CloudTransfer
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.concurrent.Executors
import kotlin.random.Random

/** The list: what was downloaded here, and what the person's other devices have. Everything on the main thread unless it says otherwise. */
@SuppressLint("StaticFieldLeak") // the application context
object Library : CloudListener {
    /** A video on its way from another device. */
    class Getting(val clip: Clip) { var part = 0f; var problem: String? = null; var stop: (() -> Unit)? = null; var stopped = false }

    private lateinit var app: Context
    private lateinit var db: SQLiteDatabase
    lateinit var cloud: Cloud; private set
    private val main = Handler(Looper.getMainLooper())
    private val work = Executors.newSingleThreadExecutor()
    private val painter = Executors.newFixedThreadPool(2)
    private val clips = LinkedHashMap<String, Clip>()
    private var order: List<Clip>? = null
    private val prefs by lazy { app.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    val getting = LinkedHashMap<String, Getting>()
    val listeners = LinkedHashSet<() -> Unit>()

    fun start(context: Context) {
        app = context.applicationContext
        db = object : SQLiteOpenHelper(app, "library.db", null, 1) {
            override fun onCreate(db: SQLiteDatabase) = db.execSQL("CREATE TABLE clip (id TEXT PRIMARY KEY, text TEXT NOT NULL, thumb BLOB)")
            override fun onUpgrade(db: SQLiteDatabase, from: Int, to: Int) {}
        }.writableDatabase
        db.rawQuery("SELECT id, text FROM clip", null).use { while (it.moveToNext()) unpack(it.getString(0), it.getString(1))?.let { c -> clips[c.id] = c } }
        cloud = Stand.cloud(app, this) ?: Cloud(app, this, log = { note(it) })
        cloud.start()
        val names = clips.keys.map(::part)
        work.execute { app.cacheDir.listFiles()?.filter { it.name.startsWith("get-") && names.none { n -> it.name.startsWith(n) } }?.forEach { it.delete() } }
        look(); back(); plan(); space {}
    }

    // What the screens show

    val all: List<Clip> get() { val now = System.currentTimeMillis(); return (order ?: clips.values.sortedByDescending { it.made }.also { order = it }).filter { it.visible(now) } }
    fun get(id: String) = clips[id]
    val waiting get() = clips.values.any { it.upload != null }
    val signedIn get() = cloud.isSignedIn
    val busy get() = getting.values.any { it.problem == null }

    var sharing get() = prefs.getBoolean("share", true); set(on) { prefs.edit().putBoolean("share", on).apply(); if (!on) clips.values.filter { it.upload != null }.forEach { uploads.drop(it.id) }; changed() }
    var wifiOnly get() = prefs.getBoolean("wifi", true); set(on) { prefs.edit().putBoolean("wifi", on).apply(); plan(again = true); changed() }

    /** The store may be closed to this account, and may open later: asked at every start and sign-in. */
    var closed get() = prefs.getBoolean("closed", false); private set(on) {
        if (on == closed) return
        prefs.edit().putBoolean("closed", on).apply(); if (on) clips.values.filter { it.upload != null }.forEach { uploads.drop(it.id) }; changed()
    }
    /** [then] gets null when it can't be known now. */
    fun space(then: (CloudSpace?) -> Unit) { if (signedIn) cloud.files.space(failed = { note(it); if (it.code == "no-files") closed = true; then(null) }) { closed = false; limit = it.biggest; then(it) } else main.post { then(null) } }

    /** The most one video may have, in bytes, as the server last said it. 0: not known yet. */
    private var limit get() = prefs.getLong("limit", 0); set(to) {
        if (to == limit) return
        prefs.edit().putLong("limit", to).apply(); clips.values.filter { it.upload != null && over(it.size, to) }.forEach { uploads.drop(it.id) }; changed()
    }
    private val shares get() = signedIn && sharing && !closed
    fun tooBig(c: Clip) = shares && c.tooBig(limit)

    /** What the panel says about sharing, or null when there is nothing to say. */
    fun sharingText(id: String): String? {
        val c = clips[id] ?: return null
        return when {
            c.shared(System.currentTimeMillis()) -> "On your devices for ${Clips.DAYS} days"
            tooBig(c) -> "Too big to share"
            c.upload == null -> null
            uploads.now?.id == id -> "Sending to your devices, ${(uploads.part * 100).toInt()}%"
            wifiOnly && metered() -> "Waiting for Wi-Fi"
            else -> "Sending to your devices"
        }
    }
    private fun metered(): Boolean { val m = app.getSystemService(ConnectivityManager::class.java); return m.getNetworkCapabilities(m.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != true }

    private fun changed() { listeners.toList().forEach { it() } }

    // What happens to a video

    /** A download is in the gallery. Not on the main thread; [then] gets its id there. */
    fun saved(v: Video, uri: Uri, size: Long, type: String, audio: Boolean, then: (String) -> Unit) {
        val thumb = if (audio) null else runCatching { small(v.thumb?.takeIf { it.startsWith("https://") }?.let(Thumb::load) ?: app.contentResolver.loadThumbnail(uri, Size(320, 320), null)) }.getOrNull()
        val from = Settings.Global.getString(app.contentResolver, Settings.Global.DEVICE_NAME) ?: android.os.Build.MODEL
        main.post {
            val c = Clip("v:%016x".format(Random.nextLong()), v.title, v.link.site.label, v.seconds, audio, v.link.url, size, type, from, true, System.currentTimeMillis(), uri = uri.toString(), upload = if (shares && !over(size, limit)) cloud.files.newId() else null)
            put(c, thumb = thumb, withThumb = true); changed(); then(c.id); plan()
            if (tooBig(c)) space { if (it != null && shares && !over(size, limit)) clips[c.id]?.takeIf { n -> n.here && n.file == null && n.upload == null }?.let { n -> put(n.copy(upload = cloud.files.newId())); changed(); plan() } } // the limit may be another one by now
        }
    }

    /** From another device to the gallery. */
    fun fetch(id: String) {
        val c = clips[id] ?: return; val file = c.file ?: return
        if (c.here || getting[id]?.let { it.problem == null } == true) return
        val g = Getting(c); getting[id] = g
        val to = File(app.cacheDir, part(id))
        val t = cloud.files.download(file, to, null, progress = { got, all -> g.part = if (all > 0) got.toFloat() / all else 0f; changed() }, failed = { e ->
            note(e)
            if (e.code == "gone") { getting.remove(id); clean(id); if (clips[id]?.file == file) unshare(id) }
            else g.problem = when (e.code) { "offline", "files-off" -> "No internet"; "disk" -> "This phone is full"; "day-full" -> "Enough for today"; "old-store" -> "Update My Apps"; else -> "Couldn't download" }
            changed()
        }, done = {
            work.execute {
                val r = runCatching { Downloads.save(to, c.title, c.audio, c.type) }
                main.post {
                    val uri = r.getOrNull()
                    if (g.stopped) { if (uri != null) work.execute { app.contentResolver.delete(uri, null, null) }; return@post }
                    if (uri == null) { note(r.exceptionOrNull()!!); g.problem = if ("ENOSPC" in "${r.exceptionOrNull()}") "This phone is full" else "Couldn't download" }
                    else { getting.remove(id); put((clips[id] ?: c.copy(file = null, until = 0)).copy(uri = "$uri")); clean(id) }
                    changed()
                }
            }
        })
        g.stop = { t.cancel() }
        DownloadService.start(app); changed()
    }

    fun stop(id: String) { val g = getting.remove(id) ?: return; g.stopped = true; g.stop?.invoke(); clean(id); changed() }

    /** Takes it off the other devices. What they saved stays there. */
    fun unshare(id: String) {
        val c = clips[id] ?: return
        stop(id); uploads.drop(id)
        if (c.file != null) { cloud.delete(id); remove(c.file) }
        put(Clips.merge(clips[id], null), id); changed()
    }

    fun deleteHere(id: String) {
        val uri = clips[id]?.uri ?: return
        uploads.drop(id)
        work.execute { if (runCatching { app.contentResolver.delete(Uri.parse(uri), null, null) }.onFailure { note(it) }.isSuccess) main.post { lost(id, uri) } }
    }

    private fun lost(id: String, uri: String) {
        if (clips[id]?.uri != uri) return
        uploads.drop(id); put(Clips.lost(clips[id]!!), id); changed()
    }

    /** Whether another app deleted files from the gallery, and what is over. */
    fun look() {
        val now = System.currentTimeMillis()
        clips.values.filter { it.over(now) }.forEach { cloud.delete(it.id); put(Clips.merge(it, null), it.id) }
        val here = clips.values.mapNotNull { c -> c.uri?.let { c.id to it } }
        if (here.isEmpty()) return
        work.execute {
            val gone = here.groupBy { it.second.substringBeforeLast('/') }.flatMap { (home, some) -> some.chunked(400).flatMap { part ->
                val ids = part.map { ContentUris.parseId(Uri.parse(it.second)) }; val found = HashSet<Long>()
                val c = runCatching { app.contentResolver.query(Uri.parse(home), arrayOf(MediaStore.MediaColumns._ID), "_id IN (${ids.joinToString()})", null, null) }.getOrNull()
                if (c == null) emptyList() // no answer is not "deleted"
                else { c.use { while (it.moveToNext()) found += it.getLong(0) }; part.filterIndexed { i, _ -> ids[i] !in found } }
            } }
            if (gone.isNotEmpty()) main.post { gone.forEach { (id, uri) -> lost(id, uri) } }
        }
    }

    // Sending

    val uploads: Uploads = Uploads(object : Uploads.Files {
        override fun newId() = cloud.files.newId()
        override fun upload(id: String, c: Clip, network: Any?, progress: (Float) -> Unit, failed: (String?) -> Unit, done: (Long, List<String>) -> Unit): () -> Unit {
            val from = try { CloudSource.of(app, Uri.parse(c.uri)) } catch (e: Exception) { // it was deleted a moment ago
                note(e); var on = true; main.post { if (on) failed("disk") }; return { on = false }
            }
            var on = true; var t: CloudTransfer? = null
            space { // the limit can change, so it is asked before every video
                if (!on) return@space
                if (over(c.size, limit)) return@space failed("file-too-big")
                t = cloud.files.upload(id, from, c.type, days = Clips.DAYS, network = network as Network?, progress = { sent, all -> progress(if (all > 0) sent.toFloat() / all else 0f) },
                failed = { note(it); failed(it.code); if (it.code == "no-files") closed = true; if (it.code == "file-too-big") limit = minOf(if (limit > 0) limit else Long.MAX_VALUE, c.size - 1) }, done = { done(it.until, it.removed) })
            }
            return { on = false; t?.cancel() }
        }
        override fun delete(id: String) = remove(id)
    }, object : Uploads.Rows {
        override fun waiting() = clips.values.filter { it.upload != null && it.here }.minByOrNull { it.made }
        override fun get(id: String) = clips[id]
        override fun put(c: Clip) { this@Library.put(c); changed() }
        override fun shared(c: Clip, removed: List<String>) {
            val now = c.copy(at = System.currentTimeMillis()); this@Library.put(now); send(listOf(now))
            clips.values.filter { it.file in removed }.forEach { cloud.delete(it.id); this@Library.put(Clips.merge(it, null), it.id) }
            changed()
        }
        override fun moved(c: Clip) = changed()
    })

    fun plan(again: Boolean = false) = ShareJob.plan(app, waiting && signedIn, wifiOnly, again)

    private fun send(some: List<Clip>) = cloud.save(some.map { CloudChange(it.id, Clips.write(it, thumb(it.id)?.let { b -> Base64.getEncoder().encodeToString(b) }.orEmpty()), it.at) })

    /** Files to delete on the server, kept until it answered. */
    private fun remove(file: String) { prefs.edit().putStringSet("remove", removing() + file).apply(); clear() }
    private fun removing() = prefs.getStringSet("remove", null).orEmpty().toSet()
    private fun clear() { if (signedIn) removing().forEach { f -> cloud.files.delete(f, failed = { note(it) }, done = { prefs.edit().putStringSet("remove", removing() - f).apply() }) } }

    // My Apps

    override fun changed(changes: List<CloudChange>) {
        db.beginTransaction()
        try {
            for (c in changes) {
                val said = c.text
                if (said == null) { stop(c.id); put(Clips.merge(clips[c.id], null), c.id); continue }
                val (theirs, thumb) = Clips.read(c.id, said, c.at) ?: continue
                put(Clips.merge(clips[c.id], theirs), c.id, thumb, true)
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        changed()
    }

    override fun sendEverything() { val now = System.currentTimeMillis(); send(clips.values.filter { it.shared(now) }) }

    override fun signedOut() {
        uploads.stop(); getting.keys.toList().forEach(::stop); prefs.edit().remove("remove").apply()
        val waited = clips.values.filter { it.upload != null }.map { "${it.id} ${it.upload}" }
        if (waited.isNotEmpty()) prefs.edit().putStringSet("waited", waited.toSet()).putString("waitedFor", prefs.getString("who", null)).apply()
        clips.values.toList().forEach { put(Clips.signedOut(it), it.id) }
        plan(); changed()
    }

    override fun status(status: CloudStatus) { if (status == CloudStatus.UpToDate) clear(); changed() }

    private var watching = 0
    /** A screen shows the list; the next one comes before the last one goes. */
    fun watch(on: Boolean) { watching += if (on) 1 else -1; cloud.live = watching > 0 }

    fun signIn(result: Intent?) { cloud.signedIn(result); back(); space {}; changed() }

    /** What waited when this same person signed out waits again; for anybody else it is forgotten. */
    private fun back() {
        val who = cloud.accountEmail ?: return
        val waited = Clips.again(prefs.getStringSet("waited", null).orEmpty(), prefs.getString("waitedFor", null), who)
        prefs.edit().putString("who", who).remove("waited").remove("waitedFor").apply()
        if (sharing) for ((id, file) in waited) clips[id]?.takeIf { it.here && it.file == null && it.upload == null }?.let { put(it.copy(upload = file)) }
        plan()
    }

    // On this phone

    private fun put(c: Clip?, id: String = c!!.id, thumb: ByteArray? = null, withThumb: Boolean = false) {
        order = null
        if (c == null) { clips.remove(id); db.delete("clip", "id = ?", arrayOf(id)); pictures.remove(id); return }
        clips[id] = c
        val v = ContentValues().apply { put("text", pack(c)); if (withThumb) put("thumb", thumb) }
        if (withThumb) pictures.remove(id)
        if (db.update("clip", v, "id = ?", arrayOf(id)) == 0) db.insertOrThrow("clip", null, v.apply { put("id", id) })
    }

    private fun pack(c: Clip) = JSONObject().put("title", c.title).put("site", c.site).put("seconds", c.seconds).put("audio", c.audio).put("link", c.link).put("size", c.size).put("type", c.type).put("from", c.from)
        .put("phone", c.phone).put("made", c.made).put("at", c.at).put("file", c.file).put("until", c.until).put("uri", c.uri).put("upload", c.upload).toString()
    private fun unpack(id: String, text: String): Clip? = runCatching {
        val j = JSONObject(text); fun s(k: String) = if (j.has(k)) j.getString(k) else null
        Clip(id, j.getString("title"), j.getString("site"), if (j.has("seconds")) j.getInt("seconds") else null, j.getBoolean("audio"), j.getString("link"), j.getLong("size"), j.getString("type"), j.getString("from"),
            j.getBoolean("phone"), j.getLong("made"), j.getLong("at"), s("file"), j.getLong("until"), s("uri"), s("upload"))
    }.getOrNull()

    private fun part(id: String) = "get-" + id.substringAfter(':')
    private fun clean(id: String) { val name = part(id); work.execute { app.cacheDir.listFiles()?.filter { it.name.startsWith(name) }?.forEach { it.delete() } } }

    // Pictures

    private val pictures = LruCache<String, Bitmap>(60)
    private fun thumb(id: String): ByteArray? = db.rawQuery("SELECT thumb FROM clip WHERE id = ?", arrayOf(id)).use { if (it.moveToFirst() && !it.isNull(0)) it.getBlob(0) else null }

    /** Now, or in a moment through [later]. */
    fun picture(id: String, later: (Bitmap?) -> Unit): Bitmap? {
        pictures.get(id)?.let { return it }
        painter.execute { val b = runCatching { thumb(id)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull(); main.post { if (b != null) pictures.put(id, b); later(b) } }
        return null
    }

    private fun small(b: Bitmap): ByteArray? {
        val f = minOf(1f, 320f / maxOf(b.width, b.height)); val s = Bitmap.createScaledBitmap(b, maxOf(1, (b.width * f).toInt()), maxOf(1, (b.height * f).toInt()), true)
        for (q in listOf(80, 65, 50, 35, 20)) { val o = ByteArrayOutputStream(); s.compress(Bitmap.CompressFormat.JPEG, q, o); if (o.size() <= Clips.THUMB / 4 * 3) return o.toByteArray() }
        return null
    }

    private fun note(e: Throwable) { if (BuildConfig.DEBUG) Log.w("Downloader", "library: $e") }
}
