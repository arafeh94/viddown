// My Apps SDK for Android: one file, for any app of the store. Copy it into the app; nothing else is needed.
// The app needs no internet permission: everything goes through My Apps on the same phone. Only Cloud.files needs it, for the bytes. In the manifest it needs:
//     <queries><package android:name="com.arafeh.myapps" /></queries>
// Making and starting a Cloud does nothing with My Apps: only signing in and openMyApps do, and nothing about the AI happens before the app looks at it, so an app works for everybody without it.
// How to use it: https://github.com/arafeh94/myapps-sdk    MIT licence
package com.arafeh.myapps.sdk

import android.content.ActivityNotFoundException
import android.content.ContentProviderClient
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Network
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.RemoteException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.random.Random

/** One thing that changed. [text] is null when it was deleted. [at] is when, in milliseconds since 1970; 0 means now. */
class CloudChange(val id: String, val text: String?, val at: Long = 0)

enum class CloudStatus { SignedOut, Connecting, UpToDate, Offline, Full }

/** What My Apps or its server answered when something was refused. */
class CloudException(message: String, val code: String? = null, cause: Throwable? = null) : IOException(message, cause)

/** What the AI on the person's PC can do for this app now. */
enum class AiState {
    /** Not known yet: it was asked for just now. */
    Checking,
    Ready,
    /** The person has to allow it once: offer "Allow", which calls [Cloud.allowAi]. */
    NeedsAllow,
    /** The PC can't answer now, or, when [CloudAi.offline], this phone has no connection. */
    Off,
    /** The PC is there, but no AI is set up on it. */
    NoAi,
    /** The app's release doesn't say that it uses AI. Hide the feature. */
    NotDeclared,
    /** Enough for today. */
    Limit,
    /** My Apps on this phone is missing or from before this: offer [Cloud.openMyApps]. */
    OldStore,
    SignedOut,
}
/** [onPhone]: it is this phone's My Apps that has to be told, about a new PC; otherwise the PC asks. The limits are in bytes, of the text as JSON. */
data class CloudAi(val state: AiState, val onPhone: Boolean = false, val offline: Boolean = false, val questionLimit: Int = 64 * 1024, val answerLimit: Int = 256 * 1024)

/** A file that this app keeps for this person. [received]: how much has arrived. [until]: when it goes, in milliseconds since 1970. [removed]: files that made room for this one. */
class CloudFile(val id: String, val size: Long, val type: String, val received: Long, val done: Boolean, val until: Long, val removed: List<String> = emptyList())
/** In bytes. [biggest] is the most that one file may have. */
class CloudSpace(val used: Long, val limit: Long, val biggest: Long, val files: List<CloudFile>)
/** What is sent: [open] gives it from a place on, again after every break. It has to stay the same until it was sent. */
class CloudSource(val size: Long, internal val length: () -> Long = { size }, internal val open: (from: Long) -> InputStream) {
    companion object {
        /** Throws an IOException when it can't be read. */
        fun of(file: File) = CloudSource(if (file.isFile) file.length() else throw IOException("No such file"), file::length) { from -> at(FileInputStream(file), from) }
        fun of(context: Context, uri: Uri): CloudSource {
            val from = context.applicationContext.contentResolver
            fun open() = from.openFileDescriptor(uri, "r") ?: throw IOException("Can't open it")
            fun length() = open().use { it.statSize.also { n -> if (n < 0) throw IOException("It doesn't say how big it is") } }
            return CloudSource(length(), ::length) { at -> at(ParcelFileDescriptor.AutoCloseInputStream(open()), at) }
        }
        private fun at(s: FileInputStream, from: Long): InputStream = try { s.channel.position(from); s } catch (e: IOException) { s.close(); throw e }
    }
}
/** A file on its way. */
class CloudTransfer internal constructor(internal val network: Network?) {
    private val main = Handler(Looper.getMainLooper()); private val stop = CountDownLatch(1); private var line: HttpURLConnection? = null; private var told = 0L
    internal val ended = CountDownLatch(1); @Volatile internal var over = false; internal var tries = 0

    /** Nothing is called any more when this is done on the main thread. What has arrived stays. From any thread, as often as you like. */
    fun cancel() { if (!end()) return; stop.countDown(); val c = synchronized(this) { line }; if (c != null) thread(isDaemon = true) { c.disconnect() } }
    /** False when it had ended already. */
    internal fun end() = synchronized(this) { !over.also { over = true } }
    internal fun check() { if (stop.count == 0L) throw CloudException("It was stopped.", "cancelled") }
    internal fun on(c: HttpURLConnection?) { synchronized(this) { line = c }; check() }
    internal fun moved(now: Long, all: Long, progress: (Long, Long) -> Unit) {
        val at = System.nanoTime(); if (told != 0L && at - told < 250_000_000 && now < all) return
        told = at; main.post { if (!over) progress(now, all) }
    }
    /** Waits before the next try, or throws what no other try will change. */
    internal fun rest(e: IOException) {
        check(); val code = (e as? CloudException)?.code
        if (code == "too-many") { stop.await(5000, TimeUnit.MILLISECONDS); return check() } // its turn comes
        if (code !in setOf(null, "offline", "ticket", "offset", "busy", "slow-down")) throw e
        if (++tries > 7) throw CloudException("Can't reach My Apps.", "offline", e)
        stop.await(minOf(16_000L, 250L shl tries) + Random.nextLong(300), TimeUnit.MILLISECONDS); check()
    }
    internal fun <T> trying(what: () -> T): T { while (true) try { check(); return what() } catch (e: IOException) { rest(e) } }
}

/** Everything here is called on the main thread. */
interface CloudListener {
    /** Other devices changed these. They count as received when this returns; if it throws, they come again. */
    fun changed(changes: List<CloudChange>)
    /**
     * The account has not seen this phone's data yet: after signing in, or when the app was removed from the account. Call save for
     * everything the app has, with the time each thing really changed, so that newer things from other devices win.
     */
    fun sendEverything()
    /** This app was signed out, here, in My Apps or from another device. The app's own data stays. */
    fun signedOut() {}
    fun status(status: CloudStatus) {}
    /** [Cloud.ai] is another one now. Only for an app that looked at it before. */
    fun aiChanged(ai: CloudAi) {}
}

/**
 * Sign in, save, delete, and hear what other devices changed. Saving never waits for the internet: changes are kept on this phone
 * until they are sent. Make one for the whole app, call [start] once, and set [live] while the person sees the app.
 */
class Cloud(context: Context, private val listener: CloudListener, database: String? = "myapps-cloud.db", private val door: Door = MyAppsDoor(context.applicationContext), private val log: (Throwable) -> Unit = {}) {
    private val app = context.applicationContext
    private val db = Store(app, database).writableDatabase
    private val gate = Any()
    private val main = Handler(Looper.getMainLooper())
    private val wake = Semaphore(0)
    private var name: String? = null; private var email: String? = null; private var epoch: String? = null
    private var signedIn = false; private var fresh = false; private var asked = false
    private var last = 0L; private var newest = 0L; private var clock = 0L; private var item = MAX_ITEM
    private var turn = 0; private var started = false; private var closed = false
    private var now = CloudStatus.SignedOut
    private var line: Closeable? = null; private var listening = false; private var wanted = false
    // About the AI. Nothing of it happens before the app looks at it. aiLine: My Apps can tell about it while it listens. aiHears: it does so now.
    private var aiNow = CloudAi(AiState.Checking); private var aiAt = 0L; private var aiAsking = false; private var aiAgain = false; private var aiLine = false; private var aiHears = false; private var aiSoon = 0L

    init {
        val s = HashMap<String, String>()
        db.rawQuery("SELECT k, v FROM state", null).use { while (it.moveToNext()) s[it.getString(0)] = it.getString(1) }
        if (s["signedIn"] == "1") {
            signedIn = true; name = s["name"]; email = s["email"]; epoch = s["epoch"]?.takeIf { it != "null" }; fresh = s["fresh"] == "1"
            last = s["last"]?.toLong() ?: 0; newest = s["newest"]?.toLong() ?: 0; item = s["item"]?.toInt() ?: MAX_ITEM; now = CloudStatus.Connecting
        }
    }

    val isSignedIn get() = synchronized(gate) { signedIn }
    val accountName get() = synchronized(gate) { name }
    val accountEmail get() = synchronized(gate) { email }
    val status get() = synchronized(gate) { now }
    /** Everything the account has is still on its way to this phone for the first time. */
    val firstTime get() = synchronized(gate) { signedIn && fresh }
    /**
     * The biggest item that can be saved now, in bytes of UTF-8. The server and the My Apps on this phone say it: 512 KB before this app ever
     * reached them, known by the time sendEverything is called, and it can change later. So ask every time.
     */
    val itemLimit get() = synchronized(gate) { item }
    /** How many changes were not sent yet. */
    val notSent get() = db.compileStatement("SELECT count(*) FROM outbox").use { it.simpleQueryForLong().toInt() }

    fun start() {
        synchronized(gate) { if (started) return; started = true }
        thread(name = "My Apps sync", isDaemon = true) { work() }
        wake.release()
    }

    /** On while the person sees the app: then changes from other devices arrive at once. Saved changes are sent either way. */
    var live: Boolean
        get() = synchronized(gate) { wanted }
        set(on) {
            val stop = synchronized(gate) {
                if (wanted == on || closed) return
                wanted = on
                if (on && !listening) { listening = true; thread(name = "My Apps listening", isDaemon = true) { listen() } }
                if (on) null else line
            }
            if (on) wake.release() else closeQuietly(stop)
        }

    // ---------------- saving ----------------

    fun save(id: String, text: String) = save(listOf(CloudChange(id, text)))
    fun delete(id: String) = save(listOf(CloudChange(id, null)))
    fun save(changes: List<CloudChange>) {
        val most = itemLimit
        for (c in changes) {
            require(goodId.matches(c.id)) { "An id has 1 to 100 letters, digits or _ . : -" }
            require(c.text == null || c.text.length <= MAX_ITEM / 3 || c.text.toByteArray().size <= most) { "Too big to sync: ${c.id}" }
        }
        if (changes.isEmpty()) return
        synchronized(gate) {
            if (!signedIn) return // after signing in, sendEverything brings it all
            db.beginTransaction()
            try {
                for (c in changes) {
                    // Never older than what this phone already received, even when its clock is behind.
                    val at = if (c.at == 0L) maxOf(System.currentTimeMillis() + clock, newest + 1).also { newest = it } else c.at
                    if ((waiting(c.id) ?: Long.MIN_VALUE) > at) continue
                    db.insertWithOnConflict("outbox", null, ContentValues().apply { put("id", c.id); put("at", at); put("text", if (c.text == null || c.text.length <= MAX_ITEM / 3) c.text else String(c.text.toByteArray())) } /* half a sign becomes one byte, as when it was measured */, SQLiteDatabase.CONFLICT_REPLACE)
                }
                write(); db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
        wake.release()
    }
    private fun waiting(id: String): Long? = db.rawQuery("SELECT at FROM outbox WHERE id = ?", arrayOf(id)).use { if (it.moveToFirst()) it.getLong(0) else null }

    // ---------------- signing in and out ----------------

    /** My Apps is on this phone and really is My Apps. Without it nobody can sign in: offer [openMyApps], which then opens its page. */
    val hasMyApps get() = app.packageManager.checkSignatures(app.packageName, MY_APPS) == PackageManager.SIGNATURE_MATCH
    /** My Apps is here, but from before other apps could sign in with it. */
    val oldMyApps get() = hasMyApps && app.packageManager.resolveContentProvider(AUTHORITY, 0) == null

    /** Start this for a result; My Apps asks the person. Then give what came back to [signedIn]. Null when My Apps is missing or old. */
    fun signInIntent(): Intent? = if (hasMyApps && !oldMyApps) Intent(SIGN_IN).setPackage(MY_APPS) else null

    /** With the result of [signInIntent], only when it was RESULT_OK. */
    fun signedIn(result: Intent?) {
        synchronized(gate) {
            signedIn = true; name = result?.getStringExtra("name"); email = result?.getStringExtra("email")
            startAgain(); turn++; db.delete("outbox", null, null); write(); aiNow = CloudAi(AiState.Checking); aiAt = 0
        }
        hangUp(); say(CloudStatus.Connecting); wake.release()
    }

    /** The person's account in My Apps, or the page to get My Apps. */
    fun openMyApps(): Intent = (if (hasMyApps) app.packageManager.getLaunchIntentForPackage(MY_APPS)?.putExtra("account", true) else null ?: Intent(Intent.ACTION_VIEW, Uri.parse(PAGE)))
        .let { it ?: Intent(Intent.ACTION_VIEW, Uri.parse(PAGE)) }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Signs this app out on this phone, also when the server can't be reached. */
    fun signOut() {
        thread(name = "My Apps sign-out") {
            try { ask("POST /v1/sign-out", JSONObject()) } catch (e: IOException) { log(e) }
            forget(synchronized(gate) { turn })
        }
    }

    private fun forget(t: Int) {
        val told = synchronized(gate) {
            if (!signedIn || t != turn) return
            signedIn = false; name = null; email = null; startAgain(); fresh = false; turn++; db.delete("outbox", null, null); write()
            val looked = aiAt != 0L; aiNow = CloudAi(AiState.Checking); aiAt = 0; looked
        }
        hangUp(); say(CloudStatus.SignedOut)
        main.post { listener.signedOut(); if (told) listener.aiChanged(CloudAi(AiState.SignedOut)) }
    }

    // ---------------- sending and receiving ----------------

    private fun work() {
        var wait = 0L
        while (true) {
            if (wait == 0L) wake.acquire() else wake.tryAcquire(wait, TimeUnit.MILLISECONDS)
            wake.drainPermits()
            val (on, t) = synchronized(gate) { if (closed) return; signedIn to turn }
            if (!on) { wait = 0; continue }
            if (status != CloudStatus.UpToDate) say(CloudStatus.Connecting)
            try {
                Thread.sleep(200) // things often change together
                if (synchronized(gate) { t == turn && fresh && !asked }) {
                    askLimit(t)
                    onMain { listener.sendEverything() }
                    synchronized(gate) { if (t == turn) asked = true }
                }
                val full = !sendAll(t)
                while (receive(t)) { /* more */ }
                if (synchronized(gate) { t != turn }) { wake.release(); wait = 0; continue }
                say(if (full) CloudStatus.Full else CloudStatus.UpToDate); wait = if (full) 5 * 60_000L else 0
            } catch (e: Exception) {
                if (synchronized(gate) { closed }) return
                log(e)
                if (e is CloudException && e.code == "signed-out") { forget(t); wait = 0; continue }
                say(CloudStatus.Offline); wait = minOf(5 * 60_000L, maxOf(1000L, wait * 2)) + Random.nextLong(500)
            }
        }
    }

    /** False when the account has no room for all of it. */
    private fun sendAll(t: Int): Boolean {
        var tries = 1
        while (true) {
            try { while (send(t)) { /* more */ }; return true }
            catch (e: CloudException) {
                if (e.code == "item-too-big" && tries < 3) { tries++; askLimit(t); continue } // the server allows less than before
                if (e.code != "full") throw e
                if (tries++ == 3 || db.compileStatement("SELECT count(*) FROM outbox WHERE text IS NULL").use { it.simpleQueryForLong() } == 0L) return false
                while (send(t, onlyDeleted = true)) { /* what the app deleted since makes room */ }
            }
        }
    }

    /** Sends one batch. True when there may be more. An item that is too big now waits until the server allows it. */
    private fun send(t: Int, onlyDeleted: Boolean = false): Boolean {
        val sent = ArrayList<Pair<Long, String>>(); val changes = JSONArray(); val body = JSONObject()
        synchronized(gate) {
            if (t != turn) return false
            var size = 0L; val which = if (onlyDeleted) "text IS NULL" else "text IS NULL OR length(CAST(text AS BLOB)) <= $item"
            db.rawQuery("SELECT n, id, at, length(CAST(text AS BLOB)) FROM outbox WHERE $which ORDER BY at, n LIMIT $BATCH", null).use {
                while (it.moveToNext()) {
                    size += 100 + it.getLong(3) * 2
                    if (sent.isNotEmpty() && size > BATCH_BYTES) break
                    val n = it.getLong(0); val text = if (it.isNull(3)) null else textOf(n, it.getInt(3))
                    sent.add(n to it.getString(1)); changes.put(JSONObject().put("id", it.getString(1)).put("at", it.getLong(2)).put("data", text ?: JSONObject.NULL))
                }
            }
            if (sent.isEmpty()) return false
            body.put("changes", changes); epoch?.let { body.put("epoch", it) }
        }
        val answer = ask("POST /v1/sync", body, t)
        synchronized(gate) {
            if (t != turn) return false
            if (answer.has("reset")) { startAgain(); write(); wake.release(); return false }
            db.beginTransaction()
            try {
                sent.forEach { db.delete("outbox", "n = ?", arrayOf("${it.first}")) } // one that changed again meanwhile has another number, and stays
                if (epoch == null) epoch = epochOf(answer)
                write(); db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
        return true
    }
    /** In pieces, because Android gives at most 2 MB of a row at once. */
    private fun textOf(n: Long, size: Int): String {
        val all = ByteArray(size); var at = 0
        while (at < size) db.rawQuery("SELECT substr(CAST(text AS BLOB), ${at + 1}, 524288) FROM outbox WHERE n = $n", null).use { it.moveToFirst(); val part = it.getBlob(0); part.copyInto(all, at); at += part.size }
        return all.toString(Charsets.UTF_8)
    }

    /** Asks for what comes after a number that is never reached: nothing, and the limit with it. */
    private fun askLimit(t: Int) { ask("GET /v1/sync?after=$NEVER", null, t); synchronized(gate) { if (t == turn) write() } }
    /** An older server says nothing, and an older My Apps doesn't pass on more. In JSON a byte can take six. */
    private fun learn(said: JSONObject, most: Int) {
        val was = item; item = minOf(said.optJSONObject("limits")?.optInt("item", MAX_ITEM) ?: MAX_ITEM, if (most == 0) MAX_ITEM else (most - 1024 * 1024) / 6)
        if (item > was && notSent > 0) wake.release() // one that was too big may fit now
    }

    /** Gets one page of what is new. True when there is more. */
    private fun receive(t: Int): Boolean {
        val (path, all) = synchronized(gate) {
            if (t != turn || (fresh && !asked)) return false
            "GET /v1/sync?after=$last" + (epoch?.let { "&epoch=$it" } ?: "") to fresh
        }
        val answer = ask(path, null, t)
        if (answer.has("reset")) { synchronized(gate) { if (t == turn) { startAgain(); write(); wake.release() } }; return false }
        val list = ArrayList<CloudChange>(); var top = 0L; val changes = answer.getJSONArray("changes")
        synchronized(gate) {
            for (i in 0 until changes.length()) {
                val c = changes.getJSONObject(i); val at = c.getLong("at"); val id = c.getString("id")
                top = maxOf(top, at)
                if (c.getBoolean("mine") && !all) continue         // this phone sent it
                if ((waiting(id) ?: Long.MIN_VALUE) >= at) continue // changed here since; that one is on its way
                list.add(CloudChange(id, if (c.isNull("data")) null else c.getString("data"), at))
            }
        }
        if (list.isNotEmpty()) onMain { if (synchronized(gate) { t == turn }) listener.changed(list) }
        synchronized(gate) {
            if (t != turn) return false
            val more = answer.getBoolean("more")
            epoch = epochOf(answer); last = answer.getLong("last"); newest = maxOf(newest, top); if (!more) fresh = false
            write(); return more
        }
    }

    /** None while the account has nothing for this app. Android's getString would make the word "null" of that, and an SDK before 27 December 2026 kept it. */
    private fun epochOf(answer: JSONObject): String? = if (answer.isNull("epoch")) null else answer.getString("epoch")
    /** Nothing this phone knows about the account's numbers counts any more. */
    private fun startAgain() { epoch = null; last = 0; fresh = true; asked = false }

    /** While [live]: one open connection on which the server says "something changed". */
    private fun listen() {
        var wait = 1000L; var again = false
        while (true) {
            val on = synchronized(gate) { if (!wanted || closed) { listening = false; return }; signedIn }
            if (on) {
                if (again) wake.release() // something may have changed while nobody listened
                try {
                    val tells = synchronized(gate) { aiLine }
                    val a = door.ask(if (tells) "GET /v1/listen?ai=1" else "GET /v1/listen", null)
                    if (a.status != 200) a.body.close()
                    else {
                        val keep = synchronized(gate) { line = a.body; wanted && signedIn && !closed && tells == aiLine }
                        try { if (keep) a.body.bufferedReader().forEachLine { if (it == "event: ready" || it == "event: changed" || it == "event: signed-out") { wait = 1000; wake.release() } else if (it == "event: ai") { synchronized(gate) { aiHears = true }; lookAi() } }
                        } finally { closeQuietly(a.body) } // also when the line broke
                    }
                    if (a.status == 401) wake.release()
                } catch (e: Exception) { if (synchronized(gate) { wanted && !closed }) log(e) } // otherwise it was hung up here
                synchronized(gate) { line = null; aiHears = false }
                again = true
            }
            var slept = 0L; val rest = if (on) wait + Random.nextLong(500) else 500
            while (slept < rest && synchronized(gate) { wanted && !closed }) { Thread.sleep(100); slept += 100 }
            if (on) wait = minOf(5 * 60_000L, wait * 2)
        }
    }
    private fun hangUp() = closeQuietly(synchronized(gate) { line })
    /** Closing can wait for a read that is going on, so never on the caller's thread. */
    private fun closeQuietly(c: Closeable?) { if (c != null) thread(isDaemon = true) { try { c.close() } catch (_: IOException) { } } }

    // ---------------- the AI on the person's PC

    /**
     * What the AI can do for this app now, as far as this phone knows. Reading it is instant and it can be read for every key that is pressed: when
     * it is old it is asked for again in the background, and [CloudListener.aiChanged] tells what is new. While [live], changes come by themselves.
     * It was true a moment ago: only a question finds out whether the PC is really there.
     */
    val ai: CloudAi get() {
        val (now, old) = synchronized(gate) {
            if (!signedIn) return CloudAi(AiState.SignedOut)
            val now = System.nanoTime(); aiNow to (aiAt == 0L || (now - aiAt) / 1_000_000 > if (now < aiSoon) 3000 else if (aiHears) 5 * 60_000 else 30_000)
        }
        if (old) lookAi(); return now
    }

    /** One look at a time; whoever wants one meanwhile gets another after it. */
    private fun lookAi() {
        synchronized(gate) { if (closed || !signedIn) return; if (aiAsking) { aiAgain = true; return }; aiAsking = true }
        thread(name = "My Apps AI", isDaemon = true) {
            while (true) {
                val t = synchronized(gate) { aiAgain = false; turn }; learnAi(aiFrom("ai-state"), t)
                synchronized(gate) { if (!aiAgain || closed || !signedIn) { aiAsking = false; return@thread } }
            }
        }
    }
    private fun aiFrom(method: String): CloudAi = try {
        val a = door.ai(method, null, null)
        CloudAi(when (a.state) { "ready" -> AiState.Ready; "needs-allow" -> AiState.NeedsAllow; "no-ai" -> AiState.NoAi; "not-declared" -> AiState.NotDeclared; "limit" -> AiState.Limit; "signed-out" -> AiState.SignedOut; else -> AiState.Off },
            a.state == "needs-allow" && a.where == "phone", a.offline, if (a.question > 0) a.question else 64 * 1024, if (a.answer > 0) a.answer else 256 * 1024)
    } catch (e: IOException) { val code = (e as? CloudException)?.code; if (code == "old-store" || code == "no-store") CloudAi(AiState.OldStore) else { log(e); CloudAi(AiState.Off, offline = true) } }
    private fun learnAi(now: CloudAi, t: Int) {
        var plain: Closeable? = null
        synchronized(gate) {
            if (t != turn || !signedIn) return
            aiAt = System.nanoTime(); val same = now == aiNow; aiNow = now
            if (!aiLine && now.state != AiState.OldStore) { aiLine = true; plain = line } // the line that is open now would not tell
            if (same) return@synchronized
            main.post { if (synchronized(gate) { t == turn }) listener.aiChanged(now) }
        }
        closeQuietly(plain); if (now.state == AiState.SignedOut) wake.release() // the next answer about sync says it properly
    }

    /** After the person pressed "Allow" in this app. My Apps asks them, on their PC, or here when the PC is new to this phone. [done] gets the state of now, on the main thread; what they answer comes to [CloudListener.aiChanged]. */
    fun allowAi(done: (CloudAi) -> Unit = {}) {
        val t = synchronized(gate) { aiSoon = System.nanoTime() + 120_000_000_000; if (signedIn) turn else -1 }
        thread(name = "My Apps AI", isDaemon = true) {
            val now = if (t < 0) CloudAi(AiState.SignedOut) else aiFrom("ai-allow").also { learnAi(it, t) }
            main.post {
                if (now.onPhone) try { app.startActivity(Intent(AI_ALLOW).setPackage(MY_APPS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: ActivityNotFoundException) { log(e) }
                done(now)
            }
        }
    }

    /**
     * Asks the AI on the person's PC. It only answers: it runs nothing and opens no files. Returns at once; one of the two is called later, on the main
     * thread, and neither after [Question.cancel]. [text] is what it is about, which may be somebody else's words; what the app wants done with it goes
     * in [instructions], never into the text. [failed] gets a [CloudException] with a code: off, needs-allow, limit, expired, offline, ...
     */
    fun ask(text: String, instructions: String? = null, failed: (CloudException) -> Unit = {}, answered: (String) -> Unit) = question(text, instructions, null, failed) { answered(it.getString("answer")) }

    /**
     * The same, for several answers in one question: [answered] gets each of the [parts] by its name, and never only some of them. Say in
     * [instructions] what each name means. 1 to 8 names, each up to 32 of a-z, 0-9 and _ and starting with a letter; others are an IllegalArgumentException.
     */
    fun askParts(text: String, instructions: String, parts: List<String>, failed: (CloudException) -> Unit = {}, answered: (Map<String, String>) -> Unit): Question {
        require(parts.size in 1..8 && parts.toSet().size == parts.size && parts.all(partName::matches)) { "Parts are 1 to 8 different names of a-z, 0-9 and _" }
        val names = parts.toList(); return question(text, instructions, names, failed) { said -> val got = said.getJSONObject("parts"); answered(names.associateWith { got.getString(it) }) }
    }

    private fun question(text: String, instructions: String?, parts: List<String>?, failed: (CloudException) -> Unit, answered: (JSONObject) -> Unit): Question {
        val q = Question(door)
        thread(name = "My Apps question", isDaemon = true) {
            var answer: JSONObject? = null; var problem: CloudException? = null
            try { if (!isSignedIn) throw CloudException("Sign in first.", "signed-out"); answer = q.run(text, instructions, parts)
            } catch (e: IOException) { problem = e as? CloudException ?: CloudException("My Apps was stopped.", "offline", e) }
            if (problem?.code in setOf("off", "no-ai", "needs-allow", "not-declared", "limit", "signed-out", "old-store")) lookAi() // it isn't what this phone thought
            main.post { if (q.end()) { val a = answer; if (a != null) answered(a) else failed(problem!!) } }
        }
        return q
    }

    /** One question to the AI. */
    class Question internal constructor(private val door: Door) {
        private val id = UUID.randomUUID().toString().replace("-", "")
        private var over = false; private var pipe: InputStream? = null

        /** Stops it, also on the PC. Nothing is called any more when this is done on the main thread. From any thread, as often as you like. */
        fun cancel() {
            if (!end()) return
            thread(name = "My Apps cancel", isDaemon = true) {
                try { door.ai("ai-cancel", id, null) } catch (_: IOException) { /* closing says it too */ }
                try { synchronized(this) { pipe }?.close() } catch (_: IOException) { }
            }
        }
        /** False when it had ended already. */
        internal fun end() = synchronized(this) { !over.also { over = true } }
        internal fun run(text: String, instructions: String?, parts: List<String>?): JSONObject {
            val stopped = CloudException("It was stopped.", "cancelled"); if (synchronized(this) { over }) throw stopped
            val body = JSONObject().put("v", 1).put("text", text); if (!instructions.isNullOrEmpty()) body.put("instructions", instructions); if (parts != null) body.put("parts", JSONArray(parts))
            val from = door.ai("ai-ask", id, body.toString()).body ?: throw CloudException("My Apps did not answer.", "failed")
            val said = from.use { if (synchronized(this) { pipe = from; over }) throw stopped; it.readBytes() }.toString(Charsets.UTF_8) // closed before it was all here, it stops there too
            val j = try { JSONObject(said) } catch (_: JSONException) { throw CloudException("My Apps was stopped.", "offline") } // without the text: that is nobody's business
            return if (j.has(if (parts == null) "answer" else "parts")) j else throw CloudException(j.optString("message").ifEmpty { "The AI did not answer. Try again." }, j.optString("error").ifEmpty { "failed" })
        }
    }

    // ---------------- files with an end date

    /** Files for this person's other devices, each for up to 7 days. Needs android.permission.INTERNET: the bytes go straight to the server, only the tickets come through My Apps. */
    val files = Files()

    /**
     * Everything here returns at once, and calls back on the main thread, but nothing after [CloudTransfer.cancel] was called there. After a break it goes on by itself, and
     * gives up with `offline` when nothing moved for about a minute; the same call again goes on where it was. Codes: docs/files.md of My Apps, section 1.
     */
    inner class Files internal constructor() {
        /** Only a test changes it: this PC, also as the emulator sees it, may do without HTTPS. */
        @Volatile var server = PAGE
            set(at) { require(at.startsWith("https://") || localServer.matches(at)) { "Only HTTPS" }; field = at.trimEnd('/') }
        private val going = HashMap<String, CloudTransfer>()

        /** For a new file. Keep it: starting again with the same id and the same file goes on with it. */
        fun newId(): String = UUID.randomUUID().toString().replace("-", "")

        /** [network]: only over this one, for example the Wi-Fi that a job was given. [progress]: how much is there, of how much; at most four times a second. */
        fun upload(id: String, from: CloudSource, type: String, days: Int = 7, network: Network? = null, progress: (Long, Long) -> Unit = { _, _ -> }, failed: (CloudException) -> Unit = {}, done: (CloudFile) -> Unit): CloudTransfer =
            transfer(id, network, failed, done) { t ->
                var said = t.trying { say("POST /v1/files", JSONObject().put("id", id).put("size", from.size).put("type", type).put("days", days)) }
                val removed = said.optJSONArray("removed")?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList()
                var f = fileOf(said.getJSONObject("file"), removed)
                while (!f.done) {
                    t.moved(f.received, f.size, progress)
                    val before = f
                    try { f = fileOf(send(t, before, said.getString("ticket"), said.getInt("part"), from, progress), removed); if (f.received > before.received) t.tries = 0
                    } catch (e: IOException) {
                        t.rest(e); said = t.trying { say("POST /v1/files/$id/put", JSONObject()) }; f = fileOf(said.getJSONObject("file"), removed)
                        if (f.received > before.received) t.tries = 0
                    }
                }
                f
            }

        /** Written next to [to] first, as `<name>.<id>.part`, and [to] is replaced when all of it is here. After a cancel that part stays, for the next time. */
        fun download(id: String, to: File, network: Network? = null, progress: (Long, Long) -> Unit = { _, _ -> }, failed: (CloudException) -> Unit = {}, done: (File) -> Unit): CloudTransfer =
            transfer(id, network, failed, done) { t ->
                val part = File(to.absoluteFile.parentFile, "${to.name}.$id.part")
                while (true) {
                    val said = t.trying { say("POST /v1/files/$id/get", JSONObject()) }; val size = said.getJSONObject("file").getLong("size")
                    if (part.length() > size) part.delete()
                    if (part.length() == size) { t.moved(size, size, progress); break }
                    val before = part.length()
                    try { receive(t, id, said.getString("ticket"), part, size, progress) } catch (e: IOException) { if (part.length() > before) t.tries = 0; t.rest(e) }
                }
                if (!part.renameTo(to) && !(to.delete() && part.renameTo(to))) throw CloudException("Can't write ${to.name}.", "disk")
                to
            }

        /** Also stops it when it is going up or coming down here. One that is gone counts as deleted. */
        fun delete(id: String, failed: (CloudException) -> Unit = {}, done: () -> Unit = {}) {
            require(fileId.matches(id)) { "An id has 32 hex digits" }; synchronized(going) { going[id] }?.cancel()
            later(CloudTransfer(null), failed, { done() }) { t -> t.trying { say("POST /v1/files/$id/delete", JSONObject()) } }
        }

        /** How much this app may keep for this person, and what is there, the newest first. */
        fun space(failed: (CloudException) -> Unit = {}, done: (CloudSpace) -> Unit) = later(CloudTransfer(null), failed, done) { t ->
            val s = t.trying { say("GET /v1/files", null) }; val list = s.getJSONArray("files"); CloudSpace(s.getLong("used"), s.getLong("limit"), s.getLong("biggest"), List(list.length()) { fileOf(list.getJSONObject(it)) })
        }

        private fun <T> transfer(id: String, network: Network?, failed: (CloudException) -> Unit, done: (T) -> Unit, work: (CloudTransfer) -> T): CloudTransfer {
            require(fileId.matches(id)) { "An id has 32 hex digits" }
            val t = CloudTransfer(network); val (before, free) = synchronized(going) { val b = going[id]; if (b != null && !b.over) b to false else { going[id] = t; b to true } }
            later(t, failed, done, { synchronized(going) { if (going[id] === t) going.remove(id) } }) {
                if (!free) throw CloudException("This file is on its way already.", "going")
                before?.ended?.await(60, TimeUnit.SECONDS) // it was cancelled, and still writes its last bytes
                work(t)
            }
            return t
        }
        private fun <T> later(t: CloudTransfer, failed: (CloudException) -> Unit, done: (T) -> Unit, after: () -> Unit = {}, work: (CloudTransfer) -> T) {
            thread(name = "My Apps file", isDaemon = true) {
                var said: T? = null; var problem: CloudException? = null
                try {
                    if (!isSignedIn) throw CloudException("Sign in first.", "signed-out")
                    if (app.checkPermission("android.permission.INTERNET", Process.myPid(), Process.myUid()) != PackageManager.PERMISSION_GRANTED) throw CloudException("The app has no internet permission.", "no-internet-permission")
                    said = work(t)
                } catch (e: IOException) { problem = e as? CloudException ?: CloudException("Can't reach My Apps.", "offline", e)
                } catch (e: JSONException) { problem = CloudException("My Apps answered something else.", "offline", e)
                } catch (e: SecurityException) { problem = CloudException("Can't read or write that file.", "disk", e) }
                catch (e: RuntimeException) { if (!t.over) throw e } // a line that was cut while it was used can end like this
                after(); t.ended.countDown()
                if (problem?.code == "signed-out") wake.release() // the next answer about sync says it properly
                main.post { if (t.end()) { val p = problem; @Suppress("UNCHECKED_CAST") if (p != null) failed(p) else done(said as T) } }
            }
        }
        private fun say(what: String, body: JSONObject?) = try { ask(what, body) } catch (e: IllegalArgumentException) { throw CloudException("Update My Apps, then try again.", "old-store", e) } // it doesn't pass this on

        private fun fileOf(j: JSONObject, removed: List<String> = emptyList()) = CloudFile(j.getString("id"), j.getLong("size"), j.getString("type"), j.getLong("received"), j.getBoolean("done"), j.getLong("until"), removed)
        private fun line(t: CloudTransfer, id: String, ticket: String): HttpURLConnection {
            val at = URL("$server/v1/files/$id/data"); val c = (t.network?.openConnection(at) ?: at.openConnection()) as HttpURLConnection
            c.instanceFollowRedirects = false; c.useCaches = false; c.connectTimeout = 15_000; c.readTimeout = 60_000; c.setRequestProperty("authorization", "Bearer $ticket"); c.setRequestProperty("accept-encoding", "identity"); t.on(c); return c
        }
        private fun refused(c: HttpURLConnection): IOException {
            val j = try { JSONObject(c.errorStream?.use { it.readBytes() }?.toString(Charsets.UTF_8).orEmpty()) } catch (_: JSONException) { JSONObject() }
            return CloudException(j.optString("error").ifEmpty { "My Apps answered ${c.responseCode}" }, j.optString("code").ifEmpty { null })
        }

        private fun send(t: CloudTransfer, f: CloudFile, ticket: String, most: Int, from: CloudSource, progress: (Long, Long) -> Unit): JSONObject {
            val length = minOf(most.toLong(), f.size - f.received); val c = line(t, f.id, ticket)
            try {
                here { from.open(f.received) }.use { data ->
                    c.requestMethod = "PUT"; c.doOutput = true; c.setFixedLengthStreamingMode(length); c.setRequestProperty("upload-offset", "${f.received}"); c.setRequestProperty("content-type", "application/octet-stream")
                    val b = ByteArray(PIECE); var sent = 0L; val out = c.outputStream
                    while (sent < length) {
                        val n = here { data.read(b, 0, minOf(b.size.toLong(), length - sent).toInt()) }; if (n < 0) throw CloudException("The file changed while it was sent.", "changed")
                        t.check(); out.write(b, 0, n); sent += n; t.moved(f.received + sent, f.size, progress)
                    }
                    if (here { from.length() } != f.size) throw CloudException("The file changed while it was sent.", "changed"); out.close()
                }
                if (c.responseCode != 200) throw refused(c)
                return JSONObject(c.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)).getJSONObject("file")
            } finally { t.on(null); c.disconnect() }
        }
        private fun receive(t: CloudTransfer, id: String, ticket: String, part: File, size: Long, progress: (Long, Long) -> Unit) {
            var at = part.length(); val c = line(t, id, ticket)
            try {
                if (at > 0) c.setRequestProperty("range", "bytes=$at-")
                val status = c.responseCode; if (status >= 400) throw refused(c)
                if (status != (if (at > 0) 206 else 200) || (at > 0 && c.getHeaderField("content-range") != "bytes $at-${size - 1}/$size")) throw IOException("Another part came")
                c.inputStream.use { data ->
                    val out = here { FileOutputStream(part, true) }
                    try {
                        val b = ByteArray(PIECE); t.moved(at, size, progress)
                        while (true) { val n = data.read(b); if (n < 0) break; t.check(); if (at + n > size) throw IOException("Too much came"); here { out.write(b, 0, n) }; at += n; t.moved(at, size, progress) }
                        here { out.fd.sync() }
                    } finally { out.close() }
                }
                if (at != size) throw IOException("Not all of it came")
            } finally { t.on(null); c.disconnect() }
        }
        /** What goes wrong in here is this phone's, not the line's: trying again doesn't help. */
        private fun <T> here(what: () -> T): T = try { what() } catch (e: IOException) { throw CloudException("Can't read or write that file.", "disk", e) }
    }

    /** With a [turn], what the answer says about the limit counts when it is still the same one. */
    private fun ask(what: String, body: JSONObject?, t: Int = -1): JSONObject {
        val a = door.ask(what, body?.toString())
        if (a.status == 0) { a.body.close(); throw CloudException("Can't reach My Apps.", "offline") }
        if (a.date > 0) synchronized(gate) { val off = a.date - System.currentTimeMillis(); clock = if (off in -5000..5000) 0 else off }
        val text = a.body.use { it.readBytes() }.toString(Charsets.UTF_8)
        val said = try { JSONObject(text) } catch (e: JSONException) { throw CloudException("My Apps answered ${a.status}", null, e) }
        if (a.status >= 400) throw CloudException(said.optString("error", "My Apps answered ${a.status}"), said.optString("code").ifEmpty { null })
        synchronized(gate) { if (t == turn) learn(said, a.most) }
        return said
    }

    private fun onMain(what: () -> Unit) {
        val done = CountDownLatch(1); var failed: Throwable? = null
        main.post { try { what() } catch (e: Exception) { failed = e } finally { done.countDown() } }
        done.await(); failed?.let { throw it }
    }
    private fun say(s: CloudStatus) { synchronized(gate) { if (now == s) return; now = s }; main.post { listener.status(s) } }

    private fun write() {
        fun keep(k: String, v: String?) {
            if (v == null) db.delete("state", "k = ?", arrayOf(k))
            else db.insertWithOnConflict("state", null, ContentValues().apply { put("k", k); put("v", v) }, SQLiteDatabase.CONFLICT_REPLACE)
        }
        keep("signedIn", if (signedIn) "1" else "0"); keep("name", name); keep("email", email); keep("epoch", epoch)
        keep("fresh", if (fresh) "1" else "0"); keep("last", "$last"); keep("newest", "$newest"); keep("item", "$item")
    }

    /** For tests: an app keeps its Cloud as long as it runs. */
    fun close() { synchronized(gate) { closed = true }; hangUp(); wake.release() }

    private class Store(context: Context, name: String?) : SQLiteOpenHelper(context, name, null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE state (k TEXT PRIMARY KEY, v TEXT NOT NULL)")
            db.execSQL("CREATE TABLE outbox (n INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT NOT NULL UNIQUE, at INTEGER NOT NULL, text TEXT)")
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}
    }

    /** How questions reach the server. A status of 0 means that it can't be reached; [Answer.most] is how many bytes may be asked at once, 0 when nobody said. */
    interface Door {
        fun ask(what: String, body: String?): Answer
        /** The AI: ai-state, ai-allow, ai-ask with an [id] and a [body], and ai-cancel with its id. ai-ask answers at once, and [AiAnswer.body] ends when the AI has answered. */
        fun ai(method: String, id: String?, body: String?): AiAnswer = throw CloudException("Update My Apps, then try again.", "old-store")
    }
    /** [question] and [answer] are the limits, 0 when nobody said. */
    class AiAnswer(val state: String? = null, val where: String? = null, val question: Int = 0, val answer: Int = 0, val offline: Boolean = false, val body: InputStream? = null)
    class Answer(val status: Int, val date: Long, val body: InputStream, val most: Int = 0)

    companion object {
        const val MY_APPS = "com.arafeh.myapps"
        const val PAGE = "https://ocivm0.tail663633.ts.net:10000"
        /** What fits in an item everywhere, also with an older server or My Apps. [itemLimit] is what fits now. */
        const val MAX_ITEM = 512 * 1024
        internal const val AUTHORITY = "com.arafeh.myapps.cloud"
        private const val SIGN_IN = "com.arafeh.myapps.SIGN_IN"
        private const val AI_ALLOW = "com.arafeh.myapps.AI_ALLOW"
        private const val NEVER = 9007199254740991
        // Bytes count double, so a batch has at most a million of them, and in JSON none takes more than six: always under the 8 MB that every
        // My Apps and server take. Something bigger goes alone, where 25 MB are allowed.
        private const val BATCH = 200
        private const val BATCH_BYTES = 2 * 1024 * 1024
        private val partName = Regex("[a-z][a-z0-9_]{0,31}")
        private val goodId = Regex("[A-Za-z0-9_.:-]{1,100}")
        private val fileId = Regex("[0-9a-f]{32}")
        private val localServer = Regex("http://(127\\.0\\.0\\.1|localhost|10\\.0\\.2\\.2)(:\\d+)?/?")
        private const val PIECE = 64 * 1024
    }
}

/** My Apps on this phone. It checks who asks, adds the key and passes the question on; bodies go through pipes. */
private class MyAppsDoor(private val app: Context) : Cloud.Door {
    override fun ask(what: String, body: String?) = call("ask", what, body) { said, from -> Cloud.Answer(said.getInt("status"), said.getLong("date"), from ?: ByteArrayInputStream(ByteArray(0)), said.getInt("most")) }
    override fun ai(method: String, id: String?, body: String?) = try {
        call(method, id, body) { said, from -> Cloud.AiAnswer(said.getString("state"), said.getString("where"), said.getInt("question"), said.getInt("answer"), said.getBoolean("offline"), from) }
    } catch (e: IllegalArgumentException) { throw CloudException("Update My Apps, then try again.", "old-store", e) } // it doesn't know the word

    private fun <T> call(method: String, what: String?, body: String?, read: (Bundle, InputStream?) -> T): T {
        // Another app could have taken the name while My Apps isn't here.
        if (app.packageManager.checkSignatures(app.packageName, Cloud.MY_APPS) != PackageManager.SIGNATURE_MATCH) throw CloudException("My Apps is not on this phone.", "no-store")
        // Unstable: when My Apps is updated or stopped, Android would otherwise stop this app with it.
        val client: ContentProviderClient = app.contentResolver.acquireUnstableContentProviderClient(Cloud.AUTHORITY) ?: throw CloudException("Update My Apps, then try again.", "old-store")
        var give: ParcelFileDescriptor? = null; var held = false
        try {
            val extras = Bundle()
            if (body != null) {
                val (read, write) = ParcelFileDescriptor.createPipe()
                give = read; extras.putParcelable("body", read)
                thread(name = "My Apps question", isDaemon = true) { try { ParcelFileDescriptor.AutoCloseOutputStream(write).use { it.write(body.toByteArray()) } } catch (_: IOException) { /* My Apps stopped reading, and its answer says why */ } }
            }
            val said = client.call(method, what, extras) ?: throw CloudException("My Apps did not answer.", "offline")
            @Suppress("DEPRECATION") val pipe = said.getParcelable<ParcelFileDescriptor>("body")
            // My Apps is held until the answer is closed. Without that Android takes it for unused and cuts its connections, also the one that listens.
            held = pipe != null
            return read(said, if (pipe == null) null else Whole(pipe) { @Suppress("DEPRECATION") client.release() })
        } catch (e: RemoteException) { throw CloudException("My Apps was stopped.", "offline", e)
        } catch (e: SecurityException) { throw CloudException("My Apps doesn't know this app.", "not-allowed", e)
        } finally { give?.close(); @Suppress("DEPRECATION") if (!held) client.release() }
    }

    /** Fails at the end when My Apps couldn't pass on all of the answer, so half of one is never taken for a whole one. */
    private class Whole(private val pipe: ParcelFileDescriptor, private val done: () -> Unit) : InputStream() {
        private val from = FileInputStream(pipe.fileDescriptor)
        override fun read(): Int { val one = ByteArray(1); return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff }
        override fun read(b: ByteArray, off: Int, len: Int): Int { val n = from.read(b, off, len); if (n < 0) pipe.checkError(); return n }
        override fun close() { try { pipe.close() } finally { done() } }
    }
}
