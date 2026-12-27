package com.arafeh.downloader

import com.arafeh.myapps.sdk.Cloud
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * In the place of My Apps, for trying an app with the test server: docs/files.md, section 6. Copy it into the app's debug sources. Call [allow] on a
 * background thread, as if the person signed in, and then cloud.signedIn(null). [app] is the app's name in the store.
 */
class TestDoor(private val who: String, private val machine: String, private val server: String = "http://10.0.2.2:8098", private val control: String = "http://10.0.2.2:8097", private val app: String = "com.arafeh.downloader", private val allowed: Regex = MAY) : Cloud.Door {
    @Volatile var key: String? = null
    fun allow() { key = JSONObject(URL("$control/key?who=$who&machine=$machine&app=$app").readText()).getString("key") }

    override fun ask(what: String, body: String?): Cloud.Answer {
        require(allowed.matches(what)) { "Not allowed: $what" } // as CloudProvider.kt does
        val k = key ?: return Cloud.Answer(401, 0, ByteArrayInputStream("""{"error":"Sign in first","code":"signed-out"}""".toByteArray()), MOST)
        val (method, path) = what.split(' '); val bytes = if (method == "POST") (body ?: "{}").toByteArray() else null
        return try {
            val c = URL(server + path).openConnection() as HttpURLConnection
            c.requestMethod = method; c.connectTimeout = 10_000; c.readTimeout = if (path.startsWith("/v1/listen")) 70_000 else 30_000; c.setRequestProperty("authorization", "Bearer $k")
            if (bytes != null) { c.doOutput = true; c.setRequestProperty("content-type", "application/json"); c.setFixedLengthStreamingMode(bytes.size); c.outputStream.use { it.write(bytes) } }
            val status = c.responseCode; Cloud.Answer(status, c.date, ((if (status < 400) c.inputStream else c.errorStream) ?: ByteArrayInputStream("{}".toByteArray())).let { object : java.io.FilterInputStream(it) { override fun close() = c.disconnect() } }, MOST) // Android's own close() must not come from another thread
        } catch (_: IOException) { Cloud.Answer(0, 0, ByteArrayInputStream(ByteArray(0))) }
    }
    companion object {
        private const val MOST = 25 * 1024 * 1024
        val BEFORE_FILES = Regex("""GET /v1/listen(\?ai=1)?|POST /v1/sync|POST /v1/sign-out|GET /v1/sync\?after=\d{1,18}(&epoch=[0-9a-f]{1,64})?""")
        val MAY = Regex("""$BEFORE_FILES|GET /v1/files|POST /v1/files(/[0-9a-f]{32}/(put|get|delete))?""")
    }
}
