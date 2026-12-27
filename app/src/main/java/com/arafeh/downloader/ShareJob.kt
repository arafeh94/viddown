package com.arafeh.downloader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper

/** Sends videos to the person's other devices when the right network is there, also after the app was closed or the phone restarted. */
class ShareJob : JobService() {
    private val main = Handler(Looper.getMainLooper())
    private var params: JobParameters? = null
    private var shown = 0L
    private val listener = { show() }

    override fun onStartJob(p: JobParameters): Boolean {
        params = p
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "Sending to your devices", NotificationManager.IMPORTANCE_LOW))
        if (Build.VERSION.SDK_INT >= 34 && p.isUserInitiatedJob) show() // Android wants to see it at once
        Library.listeners += listener
        val mine = Library.uploads.run(p.network) { again -> main.post { if (again) end(true) else settle(System.currentTimeMillis() + 20_000) } }
        if (!mine) { params = null; Library.listeners -= listener }
        return mine
    }

    /** The other devices hear of it through My Apps, and that takes a moment more. */
    private fun settle(until: Long) { if (params != null) { if (Library.cloud.notSent > 0 && System.currentTimeMillis() < until) main.postDelayed({ settle(until) }, 500) else end(false) } }

    private fun end(again: Boolean) {
        val p = params ?: return
        params = null; Library.listeners -= listener; hide(); jobFinished(p, again)
        if (!again) main.postDelayed({ Library.plan() }, 1000) // one may have come while this ended
    }

    override fun onStopJob(p: JobParameters): Boolean {
        if (params == null) return Library.waiting
        params = null; Library.listeners -= listener; main.removeCallbacksAndMessages(null); Library.uploads.stop(); hide()
        return Library.waiting
    }

    private fun hide() = getSystemService(NotificationManager::class.java).cancel(ID)

    private fun show() {
        val p = params ?: return; val now = System.currentTimeMillis(); val c = Library.uploads.now
        if (now - shown < 2000 || c == null && shown != 0L) return
        shown = now
        val percent = (Library.uploads.part * 100).toInt()
        val n = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_cloud).setColor(getColor(R.color.ac)).setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .setContentTitle(c?.title ?: "VidDown").setContentText("Sending to your devices").setProgress(100, percent, percent == 0)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)).build()
        if (Build.VERSION.SDK_INT >= 34) setNotification(p, ID, n, JOB_END_NOTIFICATION_POLICY_REMOVE) else getSystemService(NotificationManager::class.java).notify(ID, n)
    }

    companion object {
        private const val ID = 2; private const val JOB = 1; private const val CHANNEL = "send"

        /** [again]: the network it needs is another one now, so one that runs is started anew. */
        fun plan(context: Context, wanted: Boolean, wifiOnly: Boolean, again: Boolean) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            if (!wanted) { if (!Library.uploads.running) jobs.cancel(JOB); return }
            if (!again && (Library.uploads.running || jobs.getPendingJob(JOB) != null)) return
            fun job(now: Boolean) = JobInfo.Builder(JOB, ComponentName(context, ShareJob::class.java)).setRequiredNetworkType(if (wifiOnly) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true).setBackoffCriteria(30_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL).apply { if (now && Build.VERSION.SDK_INT >= 34) setUserInitiated(true) }.build()
            // One the person started has no limit of ten minutes, but Android takes it only while the app is on the screen.
            val taken = Build.VERSION.SDK_INT >= 34 && runCatching { jobs.schedule(job(true)) }.getOrNull() == JobScheduler.RESULT_SUCCESS
            if (!taken) jobs.schedule(job(false))
        }
    }
}
