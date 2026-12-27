package com.arafeh.downloader

import android.content.Context
import android.os.Process.killProcess
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread

/** One piece of work that can be stopped from any thread, also before its program has started. */
class Job {
    @Volatile var cancelled = false
        private set
    private var process: Process? = null

    @Synchronized fun attach(p: Process) {
        process = p
        if (cancelled) kill(p)
    }

    @Synchronized fun detach() { process = null }

    @Synchronized fun cancel() {
        cancelled = true
        process?.let { kill(it) }
    }

    // yt-dlp starts ffmpeg and QuickJS itself, and those outlive it unless they are stopped too.
    private fun kill(p: Process) {
        val pid = Regex("pid=(\\d+)").find(p.toString())?.groupValues?.get(1)?.toInt()
        if (pid != null) children(pid).forEach { killProcess(it) }
        p.destroy()
    }

    private fun children(root: Int): List<Int> {
        val byParent = File("/proc").listFiles().orEmpty().mapNotNull { dir ->
            val pid = dir.name.toIntOrNull() ?: return@mapNotNull null
            val stat = runCatching { File(dir, "stat").readText() }.getOrNull() ?: return@mapNotNull null
            stat.substringAfterLast(')').trim().split(' ').getOrNull(1)?.toIntOrNull()?.let { it to pid }
        }.groupBy({ it.first }, { it.second })
        val found = mutableListOf<Int>()
        val queue = ArrayDeque(listOf(root))
        while (queue.isNotEmpty()) byParent[queue.removeFirst()]?.forEach { found += it; queue += it }
        return found
    }
}

class Output(val exit: Int, val text: String, val error: String)

/** yt-dlp, run by the bundled Python, with the bundled QuickJS and ffmpeg. */
object Engine {
    private fun home(context: Context) = File(context.noBackupFilesDir, "engine")
    fun script(context: Context) = File(home(context), "yt-dlp")

    /** Unpacks Python and yt-dlp on the first run and after an app update. Blocks. */
    @Synchronized fun prepare(context: Context) {
        val home = home(context)
        val zip = File(context.applicationInfo.nativeLibraryDir, "libpython.zip.so")
        val mark = File(home, "unpacked")
        val stamp = "${zip.length()} ${BuildConfig.VERSION_CODE}"
        if (mark.exists() && mark.readText() == stamp && script(context).exists()) return
        // An app update must not bring back an older yt-dlp than the one the person has.
        val had = File(home, "updated").takeIf { it.exists() }?.readText()
        val kept = script(context).takeIf { had != null && it.exists() }?.readBytes()
        home.deleteRecursively()
        home.mkdirs()
        val root = home.canonicalPath + File.separator
        ZipInputStream(zip.inputStream().buffered()).use { z ->
            generateSequence { z.nextEntry }.forEach { e ->
                val f = File(home, e.name)
                check(f.canonicalPath.startsWith(root))
                if (e.isDirectory) f.mkdirs() else {
                    f.parentFile!!.mkdirs()
                    f.outputStream().use { z.copyTo(it) }
                }
            }
        }
        context.resources.openRawResource(com.deniscerri.ytdl.python.library.R.raw.ytdlp).use { i -> script(context).outputStream().use { i.copyTo(it) } }
        if (had != null && kept != null && newer(had, version(context) ?: "0")) { script(context).writeBytes(kept); File(home, "updated").writeText(had) }
        mark.writeText(stamp)
    }

    /** The yt-dlp in use, such as 2026.12.12. Blocks for a second or two. */
    fun version(context: Context): String? = run(context, listOf("--version"), null, Job()).text.trim().ifEmpty { null }

    /** Gets yt-dlp's newest release from its own GitHub page and checks it against the published SHA-256. True if it was newer. */
    @Synchronized fun update(context: Context): Boolean {
        val latest = open("$RELEASES/latest").let { c -> c.instanceFollowRedirects = false; c.responseCode; c.getHeaderField("Location").also { c.disconnect() } }
            ?.substringAfterLast("/tag/", "").orEmpty()
        check(Regex("[\\d.]+").matches(latest)) { "No release found" }
        val now = version(context)
        if (now != null && !newer(latest, now)) return false
        val sums = open("$RELEASES/download/$latest/SHA2-256SUMS").inputStream.use { it.reader().readText() }
        val want = sums.lines().first { it.endsWith("  yt-dlp") }.substringBefore(' ')
        val part = File(home(context), "yt-dlp.part")
        open("$RELEASES/download/$latest/yt-dlp").inputStream.use { i -> part.outputStream().use { i.copyTo(it) } }
        val got = MessageDigest.getInstance("SHA-256").digest(part.readBytes()).joinToString("") { "%02x".format(it) }
        if (got != want) { part.delete(); error("The download doesn't match its checksum") }
        check(part.renameTo(script(context))) // in one step: a running yt-dlp keeps its old file
        File(home(context), "updated").writeText(latest)
        return true
    }

    internal fun newer(a: String, b: String): Boolean {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 }).let { if (it != 0) return it > 0 }
        return false
    }

    private const val RELEASES = "https://github.com/yt-dlp/yt-dlp/releases"
    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply { connectTimeout = 15_000; readTimeout = 30_000 }

    /** Blocks until yt-dlp ends. The link goes in after "--", so it can never be read as an option. */
    fun run(context: Context, options: List<String>, link: String?, job: Job, onLine: (String) -> Unit = {}): Output {
        val libs = context.applicationInfo.nativeLibraryDir
        val home = home(context)
        val command = listOf("$libs/libpython.so", script(context).path, "--ignore-config",
            "--cache-dir", File(context.cacheDir, "yt-dlp").path,
            "--js-runtimes", "quickjs:$libs/libqjs.so", "--ffmpeg-location", "$libs/libffmpeg.so") +
            options + if (link == null) emptyList() else listOf("--", link)
        val builder = ProcessBuilder(command).directory(context.cacheDir)
        builder.environment().putAll(mapOf(
            "LD_LIBRARY_PATH" to libs, "PYTHONHOME" to "$home/usr", "HOME" to home.path, "TMPDIR" to context.cacheDir.path,
            "SSL_CERT_FILE" to "$home/usr/etc/tls/cert.pem", "PYTHONIOENCODING" to "utf-8"))
        val process = builder.start()
        job.attach(process)
        try {
            process.outputStream.close()
            var error = ""
            val reader = thread { error = runCatching { process.errorStream.reader().readText() }.getOrDefault("") }
            val text = StringBuilder()
            runCatching { process.inputStream.bufferedReader().forEachLine { text.append(it).append('\n'); onLine(it) } }
            reader.join()
            return Output(process.waitFor(), text.toString(), error)
        } finally {
            job.detach()
        }
    }
}
