package com.arafeh.downloader

import android.content.Context
import com.arafeh.myapps.sdk.Cloud
import com.arafeh.myapps.sdk.CloudListener
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/**
 * Test builds can use the test server on the PC instead of My Apps (docs/files.md of My Apps, section 6). It is on when files/stand names a person and a machine:
 *     adb shell run-as com.arafeh.downloader sh -c 'echo ann phone > files/stand'
 */
object Stand {
    private const val PC = "http://10.0.2.2" // seen from the emulator; the server runs with PORTS=8398,8397
    fun cloud(context: Context, listener: CloudListener): Cloud? {
        val (who, machine) = File(context.filesDir, "stand").takeIf { it.exists() }?.readText()?.trim()?.split(' ') ?: return null
        val door = TestDoor(who, machine, "$PC:8398", "$PC:8397"); val ready = CountDownLatch(1)
        val kept = File(context.filesDir, "stand.key") // as My Apps keeps it, so a start without a network stays signed in
        if (kept.exists()) door.key = kept.readText()
        else { thread { runCatching { door.allow(); kept.writeText(door.key!!) }; ready.countDown() }; ready.await() }
        return Cloud(context, listener, door = door, log = { android.util.Log.w("Downloader", "cloud: $it") }).also { it.files.server = "$PC:8398"; if (!it.isSignedIn) it.signedIn(android.content.Intent().putExtra("name", "Ann Test").putExtra("email", "ann@example.com")) }
    }
}
