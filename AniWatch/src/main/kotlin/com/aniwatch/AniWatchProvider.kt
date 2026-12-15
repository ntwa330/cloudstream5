package com.aniwatch

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

class AniWatchProvider : MainAPI() {
    override var mainUrl = "https://aniwatchtv.ws"
    override var name = "AniWatch"
    override val hasMainPage = true
    override var lang = "en"
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie, TvType.OVA)

    override val mainPage = mainPageOf(
        "$mainUrl/home" to "Home",
        "$mainUrl/most-popular?page=" to "Most Popular",
        "$mainUrl/recently-updated?page=" to "Latest Episodes",
        "$mainUrl/new-anime?page=" to "New On AniWatch",
        "$mainUrl/top-airing?page=" to "Top Airing",
        "$mainUrl/movie?page=" to "Movies",
        "$mainUrl/tv?page=" to "TV Series",
    )

    private val ajaxHeaders get() = mapOf(
        "X-Requested-With" to "XMLHttpRequest",
        "Referer" to "$mainUrl/"
    )

    // detail pages look like https://aniwatchtv.ws/slug-1234  (not /watch/..., not /genres/...)
    private val detailPathRegex = Regex("""^/(?:watch/)?[a-z0-9][a-z0-9\-.%]*-\d+/?$""", RegexOption.IGNORE_CASE)

    private fun Element.toResult(): SearchResponse? {
        val rawHref = attr("href").substringBefore("#").substringBefore("?")
        val absolute = fixUrl(rawHref)
        val path = runCatching { java.net.URI(absolute).path }.getOrNull() ?: return null
        if (!detailPathRegex.matches(path)) return null

        val img = selectFirst("img") ?: parent()?.selectFirst("img")
        val title = attr("title")
            .ifBlank { selectFirst(".film-name, .dynamic-name")?.text().orEmpty() }
            .ifBlank { img?.attr("alt").orEmpty() }
            .ifBlank { text() }
            .trim()
        if (title.isBlank()) return null

        val posterRaw = img?.let {
            it.attr("data-src").ifBlank { it.attr("data-lazy-src") }.ifBlank { it.attr("src") }
        }.orEmpty()
        val poster = posterRaw.takeIf { it.isNotBlank() }?.let { fixUrl(it) }
        return newAnimeSearchResponse(title, absolute, TvType.Anime) { this.posterUrl = poster }
    }

    private fun Document.results(): List<SearchResponse> =
        select("a[href]").mapNotNull { it.toResult() }.distinctBy { it.url }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val pageUrl = if (request.data.endsWith("=")) request.data + page else request.data
        val doc = app.get(pageUrl, headers = mapOf("Referer" to "$mainUrl/")).document
        return newHomePageResponse(request.name, doc.results(), hasNext = true)
    }

    override suspend fun search(query: String): List<SearchResponse> =
        app.get("$mainUrl/search?keyword=${query.encodeUri()}").document.results()

    override suspend fun load(url: String): LoadResponse {
        val doc = app.get(url).document
        val title = doc.selectFirst("h1, h2.film-name, .film-name")?.text()?.trim()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content").orEmpty()
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
            ?: doc.selectFirst(".film-poster img, .anisc-poster img")?.attr("src")
        val plot = doc.selectFirst(".film-description .text, .film-description, meta[name=description]")
            ?.let { if (it.tagName() == "meta") it.attr("content") else it.text() }
        val ratingText = doc.selectFirst("[class*=score], [class*=rating], .tick-item.tick-rate")?.text()
        val rating = Regex("""\d+(\.\d+)?""").find(ratingText.orEmpty())?.value
        val genres = doc.select("a[href*=/genres/]").map { it.text() }.distinct()

        val cleanUrl = url.substringBefore("?").trimEnd('/')
        val slug = cleanUrl.substringAfterLast("/")
        val numericId = doc.selectFirst("[data-id]")?.attr("data-id")?.takeIf { it.isNotBlank() }
            ?: slug.substringAfterLast("-")
        val episodes = getEpisodes(numericId, slug, cleanUrl)

        val isMovie = episodes.size <= 1 && doc.text().contains("Movie", ignoreCase = true)
        return newAnimeLoadResponse(title, url, if (isMovie) TvType.AnimeMovie else TvType.Anime) {
            this.posterUrl = poster
            this.plot = plot
            this.tags = genres
            rating?.let { this.score = Score.from10(it) }
            addEpisodes(DubStatus.Subbed, episodes)
        }
    }

    private suspend fun getEpisodes(numericId: String, slug: String, watchUrl: String): List<Episode> {
        // 1) HiAnime-style AJAX endpoint (verify in DevTools; adjust if the site differs)
        val ajax = runCatching {
            val html = app.get("$mainUrl/ajax/v2/episode/list/$numericId", headers = ajaxHeaders)
                .parsedSafe<HtmlRes>()?.html
            html?.let { Jsoup.parse(it, mainUrl).select("a[href*=ep=]") }
        }.getOrNull()
        // 2) fallback: parse the watch page
        val anchors = if (!ajax.isNullOrEmpty()) ajax else
            app.get(watchUrl).document.select("a[href*=ep=]")

        return anchors.distinctBy { it.attr("href") }.mapIndexed { i, a ->
            val num = a.attr("data-number").toIntOrNull()
                ?: Regex("""\d+""").find(a.text())?.value?.toIntOrNull() ?: (i + 1)
            newEpisode(fixUrl(a.attr("href"))) {
                this.name = a.attr("title").ifBlank { "Episode $num" }
                this.episode = num
            }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        var found = false
        val epId = data.substringAfter("ep=", "").substringBefore("&")

        // AJAX servers -> sources -> iframe link -> built-in extractors
        if (epId.isNotBlank()) {
            runCatching {
                val serversHtml = app.get("$mainUrl/ajax/v2/episode/servers?episodeId=$epId", headers = ajaxHeaders)
                    .parsedSafe<HtmlRes>()?.html ?: return@runCatching
                Jsoup.parse(serversHtml).select("[data-id]").forEach { s ->
                    val sid = s.attr("data-id")
                    val link = app.get("$mainUrl/ajax/v2/episode/sources?id=$sid", headers = ajaxHeaders)
                        .parsedSafe<LinkRes>()?.link
                    if (!link.isNullOrBlank()) {
                        loadExtractor(link, "$mainUrl/", subtitleCallback, callback)
                        found = true
                    }
                }
            }
        }

        // Fallback: iframes directly in the watch page
        if (!found) {
            app.get(data).document.select("iframe[src]").forEach {
                loadExtractor(fixUrl(it.attr("src")), "$mainUrl/", subtitleCallback, callback)
                found = true
            }
        }
        return found
    }

    data class HtmlRes(val html: String? = null)
    data class LinkRes(val link: String? = null)

    private fun String.encodeUri() = java.net.URLEncoder.encode(this, "UTF-8")
}
