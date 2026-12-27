package com.arafeh.downloader

/** Sends what waits, one after the other. Only the main thread calls it, and it is called back there. */
class Uploads(private val files: Files, private val rows: Rows) {
    interface Files {
        fun newId(): String
        /** Going on with an [id] that was started before never sends anything twice. Returns how to stop it. */
        fun upload(id: String, c: Clip, network: Any?, progress: (Float) -> Unit, failed: (String?) -> Unit, done: (until: Long, removed: List<String>) -> Unit): () -> Unit
        fun delete(id: String)
    }
    interface Rows {
        /** The oldest one with an upload id. */
        fun waiting(): Clip?
        fun get(id: String): Clip?
        fun put(c: Clip)
        fun shared(c: Clip, removed: List<String>)
        fun moved(c: Clip)
    }

    var now: Clip? = null; private set
    var part = 0f; private set
    private var stopNow: (() -> Unit)? = null
    private var network: Any? = null
    private var end: ((again: Boolean) -> Unit)? = null
    private var renewed: String? = null
    val running get() = end != null

    /** False when it runs already. [end] says whether it should be tried again later. */
    fun run(network: Any?, end: (again: Boolean) -> Unit): Boolean {
        if (running) return false
        this.network = network; this.end = end; renewed = null; next(); return true
    }

    /** What arrived stays on the server, and the next [run] goes on from there. */
    fun stop() { end = null; halt() }

    /** This one doesn't have to be sent any more. */
    fun drop(id: String) {
        val c = rows.get(id) ?: return; val file = c.upload ?: return
        val going = now?.id == id
        if (going) halt()
        rows.put(c.copy(upload = null)); files.delete(file)
        if (going && running) next()
    }

    private fun halt() { stopNow?.invoke(); stopNow = null; now = null; part = 0f }
    private fun over(again: Boolean) { halt(); val e = end; end = null; e?.invoke(again) }

    private fun next() {
        halt()
        val c = rows.waiting() ?: return over(false)
        now = c
        stopNow = files.upload(c.upload!!, c, network, { if (now?.id == c.id) { part = it; rows.moved(c) } }, { failed(c, it) }) { until, removed ->
            if (now?.id != c.id) return@upload
            val was = rows.get(c.id)
            if (was != null) rows.shared(was.copy(file = c.upload, until = until, upload = null), removed - c.upload)
            next()
        }
    }

    private fun failed(c: Clip, code: String?) {
        if (now?.id != c.id) return
        val was = rows.get(c.id)
        when (code) {
            // The server knows this id as something else, or no longer: once with a new one.
            "changed", "id-used", "gone" -> { if (was != null) rows.put(was.copy(upload = if (renewed == c.id) null else files.newId())); renewed = c.id; next() }
            "file-too-big", "no-files", "disk" -> { if (was != null) rows.put(was.copy(upload = null)); next() }
            "signed-out", "no-internet-permission", "old-store", "no-store" -> over(false)
            else -> over(true)
        }
    }
}
