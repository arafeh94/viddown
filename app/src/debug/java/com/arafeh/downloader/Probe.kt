package com.arafeh.downloader

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlin.concurrent.thread

/** Engine check from adb only: am broadcast -n com.arafeh.downloader/.Probe --esa args ... --es link ... */
class Probe : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        thread {
            val began = System.currentTimeMillis()
            try {
                Engine.prepare(app)
                Log.i("Probe", "ready after ${System.currentTimeMillis() - began} ms")
                if (intent.getBooleanExtra("update", false)) Log.i("Probe", "updated ${Engine.update(app)}")
                Log.i("Probe", "yt-dlp ${Engine.version(app)}")
                val dir = app.cacheDir.resolve("probe").apply { mkdirs() }
                val r = Engine.run(app, listOf("-P", dir.path) + intent.getStringArrayExtra("args").orEmpty(), intent.getStringExtra("link"), Job()) { Log.i("Probe", it) }
                app.cacheDir.resolve("probe.json").writeText(r.text)
                r.error.lines().forEach { Log.i("Probe", "err $it") }
                Log.i("Probe", "END exit ${r.exit} after ${System.currentTimeMillis() - began} ms " + dir.listFiles().orEmpty().joinToString { "${it.name}=${it.length()}" })
            } catch (e: Throwable) {
                Log.e("Probe", "END failed", e)
            }
        }
    }
}
