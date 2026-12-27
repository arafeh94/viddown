package com.arafeh.downloader

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebStorage
import java.io.File

/** The person's own Instagram sign-in: only its cookies, only in the app's private storage, never in a backup. */
object Instagram {
    private fun file(context: Context) = File(context.noBackupFilesDir, "instagram.txt")
    fun signedIn(context: Context) = file(context).exists()

    /** Takes the cookies over once the page has signed in. False while it hasn't. */
    fun keep(context: Context): Boolean {
        val all = CookieManager.getInstance().getCookie("https://www.instagram.com/").orEmpty().split(';').map { it.trim() }.filter { '=' in it }
        if (all.none { it.startsWith("sessionid=") && it.length > 12 }) return false
        val until = System.currentTimeMillis() / 1000 + 365L * 24 * 3600
        val part = File(context.noBackupFilesDir, "instagram.part")
        part.writeText("# Netscape HTTP Cookie File\n" + all.joinToString("") { ".instagram.com\tTRUE\t/\tTRUE\t$until\t${it.substringBefore('=')}\t${it.substringAfter('=')}\n" })
        part.renameTo(file(context))
        clearPage()
        return true
    }

    /** yt-dlp writes to the file it gets, and two run at once, so each gets its own copy. */
    fun copyTo(context: Context, dir: File): File? = if (signedIn(context)) file(context).copyTo(File(dir, "cookies.txt"), overwrite = true) else null

    fun signOut(context: Context) { file(context).delete(); clearPage() }

    fun clearPage() { CookieManager.getInstance().run { removeAllCookies(null); flush() }; WebStorage.getInstance().deleteAllData() }
}
