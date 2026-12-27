// SPDX-License-Identifier: GPL-3.0-only
package com.arafeh.downloader

enum class Site(val label: String) { YOUTUBE("YouTube"), TIKTOK("TikTok"), INSTAGRAM("Instagram") }

class Link(val url: String, val site: Site, val key: String)

/** Finds links to one video, or to a list of them. ClipVault's VideoLinks has the same rules and the same test cases. */
object Links {
    const val MOST = 50
    private val LINK = Regex("https?://([^/?#\\s]+)([a-z0-9\\-._~:/?#\\[\\]@!$&'()*+,;=%]*)", RegexOption.IGNORE_CASE)
    private val YOUTUBE = Regex("/(?:shorts|live)/([\\w-]+)/?")
    private val ONE = Regex("/([\\w-]+)/?")
    private val TIKTOK = Regex("/@[\\w.-]+/video/(\\d+)/?")
    private val TIKTOK_SHORT = Regex("/t/([\\w-]+)/?")
    private val INSTAGRAM = Regex("(?:/[\\w.]+)?/(?:reels?|p|tv)/([\\w-]+)/?")
    private val INSTAGRAM_SHARE = Regex("/share/((?:(?:reels?|p|tv)/)?[\\w-]+)/?")

    /** The links in [text], each video once, at most [MOST]. */
    fun find(text: String): List<Link> = LINK.findAll(text.take(100_000))
        .mapNotNull { read(it.value.trimEnd('.', ',', ';', ':', '!', '?', '\'', ')', ']', '*')) }
        .distinctBy { it.key }.take(MOST).toList()

    fun read(link: String): Link? {
        val (host, rest) = LINK.matchEntire(link)?.destructured ?: return null
        val path = rest.substringBefore('#').substringBefore('?')
        fun Regex.id() = matchEntire(path)?.groupValues?.get(1)
        fun query(name: String) = rest.substringBefore('#').substringAfter('?', "").split('&').firstOrNull { it.startsWith("$name=") }?.substringAfter('=')?.ifEmpty { null }
        fun link(site: Site, key: String?) = key?.let { Link(link, site, "$site $it") }
        return when (host.lowercase().removePrefix("www.")) {
            "youtu.be" -> link(Site.YOUTUBE, ONE.id())
            "youtube.com", "m.youtube.com", "music.youtube.com" -> link(Site.YOUTUBE, when (path.trimEnd('/')) {
                "/watch" -> query("v")
                "/playlist" -> query("list")?.let { "list $it" }
                else -> YOUTUBE.id()
            })
            "vm.tiktok.com", "vt.tiktok.com" -> link(Site.TIKTOK, ONE.id()?.let { "short $it" })
            "tiktok.com" -> link(Site.TIKTOK, TIKTOK.id() ?: TIKTOK_SHORT.id()?.let { "short $it" })
            "instagram.com" -> link(Site.INSTAGRAM,
                if (path.startsWith("/share/")) INSTAGRAM_SHARE.id()?.takeIf { it !in listOf("reel", "reels", "p", "tv") }?.let { "share ${it.substringAfter('/')}" } else INSTAGRAM.id())
            else -> null
        }
    }
}
