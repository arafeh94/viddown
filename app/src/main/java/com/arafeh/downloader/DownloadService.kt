package com.arafeh.downloader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.PowerManager

/** Keeps the downloads going while no panel is open, and shows how far they are. */
class DownloadService : Service() {
    private val manager by lazy { getSystemService(NotificationManager::class.java) }
    private val lock by lazy { getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Downloader:download") }
    private val told = HashSet<Int>()
    private var shown = 0L
    private var said = ""
    private val listener = { show() }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == CANCEL) cancel()
        manager.createNotificationChannel(NotificationChannel(NOW, "Downloading", NotificationManager.IMPORTANCE_LOW))
        manager.createNotificationChannel(NotificationChannel(DONE, "Finished", NotificationManager.IMPORTANCE_DEFAULT))
        startForeground(1, progress(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (!lock.isHeld) lock.acquire(6 * 3600_000L)
        Downloads.listeners += listener; Library.listeners += listener
        show()
        return START_NOT_STICKY
    }

    // Android allows six hours a day.
    override fun onTimeout(startId: Int, fgsType: Int) { cancel(); stopSelf() }
    private fun cancel() { Downloads.all.toList().filter { it.started }.forEach { Downloads.cancel(it) }; Library.getting.keys.toList().forEach(Library::stop) }

    override fun onDestroy() { Downloads.listeners -= listener; Library.listeners -= listener; if (lock.isHeld) lock.release() }

    private fun show() {
        for (s in Downloads.all) if (!s.finished) told -= s.id else if (told.add(s.id) && s.id != open) result(s)?.let { manager.notify(100 + s.id, it) }
        if (!Downloads.busy && !Library.busy) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return }
        // Every new version replaces the Cancel button, and a tap at that moment opens the panel instead: so only now and then.
        val now = System.currentTimeMillis()
        if (now - shown < 3000) return
        val next = progress(); val text = "${next.extras.getCharSequence(Notification.EXTRA_TITLE)} ${next.extras.getCharSequence(Notification.EXTRA_TEXT)}"
        if (text == said) return
        shown = now; said = text
        manager.notify(1, next)
    }

    private fun progress(): Notification {
        val sessions = Downloads.all.filter { it.started && !it.finished }
        val rows = sessions.flatMap { it.rows }.filter { it.state != State.CANCELLED }
        val got = Library.getting.values.filter { it.problem == null } // from the person's other devices
        val parts = rows.map { it.done } + got.map { it.part }
        val done = if (parts.isEmpty()) 0 else (parts.sum() / parts.size * 100).toInt()
        val b = Notification.Builder(this, NOW).setSmallIcon(R.drawable.ic_down).setColor(getColor(R.color.ac)).setOngoing(true).setOnlyAlertOnce(true)
            .setContentTitle((rows.map { it.video?.title } + got.map { it.clip.title }).singleOrNull() ?: "Downloading ${parts.size} videos")
            .setContentText("$done%").setProgress(100, done, done == 0)
            .addAction(Notification.Action.Builder(null, "Cancel", PendingIntent.getService(this, 0, Intent(this, DownloadService::class.java).setAction(CANCEL), PendingIntent.FLAG_IMMUTABLE)).build())
        b.setContentIntent(sessions.lastOrNull()?.let { panel(it.id) } ?: PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE))
        return b.build()
    }

    private fun result(s: Session): Notification? {
        val saved = s.rows.count { it.state == State.SAVED }
        val failed = s.rows.count { it.state == State.FAILED }
        if (saved + failed == 0) return null
        val text = when { failed == 0 -> if (s.audio) "Saved to Music" else "Saved to your gallery"; saved == 0 -> "Couldn't download"; else -> "$saved of ${s.rows.size} saved" }
        return Notification.Builder(this, DONE).setSmallIcon(R.drawable.ic_down).setColor(getColor(R.color.ac)).setAutoCancel(true)
            .setContentTitle(text).setContentText(s.rows.singleOrNull()?.video?.title ?: "${s.rows.size} videos").setContentIntent(panel(s.id)).build()
    }

    private fun panel(id: Int) = PendingIntent.getActivity(this, id, Intent(this, PanelActivity::class.java).putExtra(PanelActivity.SESSION, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    companion object {
        private const val NOW = "now"; private const val DONE = "done"; private const val CANCEL = "cancel"
        /** The session on the screen, which needs no notification when it ends. */
        var open: Int? = null
        fun start(context: Context) { context.startForegroundService(Intent(context, DownloadService::class.java)) }
    }
}
