package com.arafeh.downloader

/** Why a link couldn't be opened or saved, in words for the person. */
enum class Problem(val title: String, val text: String) {
    OFFLINE("No internet", "Check your connection and try again."),
    GONE("Can't open this video", "It is private, removed or not shown here."),
    SIGN_IN("Instagram wants you to sign in", "This post can't be opened without an account.\nYour sign-in stays on this phone."),
    NO_VIDEO("No video here", "This post has no video in it."),
    LIVE("Still live", "Try again when the live video has ended."),
    PROTECTED("Can't save this video", "It is copy-protected."),
    REFUSED("The site said no for now", "It is refusing this connection. Try again later."),
    FULL("Not enough space", "Free up some space and try again."),
    CHANGED("Couldn't open this link", "The site may have changed. An update can fix that.");

    companion object {
        private fun has(vararg words: String): (String) -> Boolean = { t -> words.any { it in t } }
        private val RULES = listOf(
            has("no space left") to FULL,
            has("failed to resolve", "network is unreachable", "connection refused", "timed out", "no route to host", "connection reset", "connection abort") to OFFLINE,
            has("not a bot", "http error 403", "http error 429", "too many requests") to REFUSED,
            has("drm") to PROTECTED,
            has("there is no video in this post", "no video formats found", "no video could be found") to NO_VIDEO,
            has("live event will begin", "premieres in", "is not currently live") to LIVE,
            has("private", "removed", "unavailable", "not available", "terminated", "members-only", "join this channel", "confirm your age", "does not exist",
                "ip address is blocked from accessing this post", "http error 404", "unsupported url: https://www.tiktok.com") to GONE,
        )

        /** Reads yt-dlp's messages. [signedIn] is about Instagram: asking again wouldn't help then. */
        fun of(error: String, site: Site, signedIn: Boolean): Problem {
            val t = error.lines().filter { it.startsWith("ERROR") }.joinToString("\n").ifEmpty { error }.lowercase()
            if (site == Site.INSTAGRAM && has("empty media response", "login required", "log in", "--cookies", "not granting access", "registered users")(t)) return if (signedIn) GONE else SIGN_IN
            return RULES.firstOrNull { it.first(t) }?.second ?: CHANGED
        }

        /** The video itself is the reason, so asking the site another way changes nothing. */
        fun certain(error: String) = has("private video", "video is private", "removed", "terminated", "no space left", "failed to resolve", "network is unreachable")(error.lowercase())
    }
}
