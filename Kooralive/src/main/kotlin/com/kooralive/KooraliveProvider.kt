package com.kooralive

import com.lagradost.cloudstream3.*
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import com.lagradost.cloudstream3.utils.ExtractorLink
import java.net.URI

class KooraliveProvider : MainAPI() {
    override var mainUrl = "https://kooralives.com.im"
    override var name = "Koora Live"
    override val hasMainPage = true
    override var lang = "ar"
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Movie)

    override val mainPage = mainPageOf(
        "$mainUrl/matches-today/" to "مباريات اليوم",
        "$mainUrl/matches-yesterday/" to "مباريات الأمس"
    )

    private data class MatchItem(
        val title: String,
        val description: String,
        val url: String
    )

    private fun safeMatchUrl(candidate: String): String? {
        return runCatching {
            val uri = URI(candidate)
            val host = uri.host?.lowercase() ?: return null
            if (host != "kooralives.com.im" && host != "www.kooralives.com.im") return null
            if (uri.scheme != "https" && uri.scheme != "http") return null
            uri.toString()
        }.getOrNull()
    }

    private fun Element.matchPageUrl(): String? {
        var node: Element? = this
        repeat(6) {
            val current = node ?: return null
            val anchor = if (current.tagName() == "a" && current.hasAttr("href")) {
                current
            } else {
                current.selectFirst("a[href]")
            }
            val candidate = anchor?.absUrl("href")
            if (!candidate.isNullOrBlank()) {
                safeMatchUrl(candidate)?.let { return it }
            }
            node = current.parent()
        }
        return null
    }

    private fun Element.matchItem(): MatchItem? {
        val images = select("img[alt]").map { it.attr("alt").trim() }
            .filter { it.isNotBlank() && it.length < 80 }.distinct()
        val teamNodes = select(
            ".team-name, .team, .event-team, .home-team, .away-team, .right-team, .left-team"
        ).map { it.text().trim() }.filter { it.isNotBlank() }.distinct()
        val teams = if (teamNodes.size >= 2) teamNodes.take(2) else images.take(2)
        if (teams.size < 2) return null

        val pageUrl = matchPageUrl() ?: return null
        val allText = text().replace(Regex("\\s+"), " ").trim()
        val score = select(".result, .score, .match-result, .event-result, .match-time, .time")
            .firstOrNull()?.text()?.trim().orEmpty()
        val status = select(".match-status, .status, .event-status, .state")
            .firstOrNull()?.text()?.trim().orEmpty()
        val channel = select(".channel, .match-channel, .tv, .broadcast")
            .firstOrNull()?.text()?.trim().orEmpty()
        val league = select(".league, .competition, .tournament, .match-league")
            .firstOrNull()?.text()?.trim().orEmpty()
        val summary = listOf(score, status, channel, league)
            .filter { it.isNotBlank() }.distinct().joinToString(" • ")

        return MatchItem(
            title = "${teams[0]}  -  ${teams[1]}",
            description = summary.ifBlank { allText },
            url = pageUrl
        )
    }

    private fun Element.findMatchCard(): Element? {
        var node: Element? = this
        repeat(6) {
            val current = node ?: return null
            val imageCount = current.select("img[alt]").map { it.attr("alt").trim() }
                .filter { it.isNotBlank() }.distinct().size
            val text = current.text()
            val hasState = listOf("انتهت", "جارية الان", "جارية الآن", "لم تبدأ", "بعد قليل")
                .any { text.contains(it) }
            if (imageCount >= 2 && hasState) return current
            node = current.parent()
        }
        return null
    }

    private fun parseMatches(html: String): List<SearchResponse> {
        val doc = Jsoup.parse(html, mainUrl)
        val cards = linkedMapOf<String, MatchItem>()
        doc.select(".match-container, .match-card, .match-event, .item-match, .event-item, .match")
            .forEach { element ->
                element.matchItem()?.let { cards[it.url] = it }
            }
        if (cards.isEmpty()) {
            doc.select("img[alt]").forEach { image ->
                image.findMatchCard()?.matchItem()?.let { cards[it.url] = it }
            }
        }
        return cards.values.map { match ->
            newMovieSearchResponse(
                match.title + if (match.description.isNotBlank()) " | " + match.description else "",
                match.url,
                TvType.Movie
            )
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val response = app.get(request.data, headers = mapOf("Referer" to "$mainUrl/"))
        return newHomePageResponse(request.name, parseMatches(response.text), hasNext = false)
    }

    override suspend fun search(query: String): List<SearchResponse> = emptyList()

    override suspend fun load(url: String): LoadResponse {
        val matchUrl = safeMatchUrl(url) ?: throw IllegalArgumentException("رابط المباراة غير صالح")
        val response = app.get(matchUrl, headers = mapOf("Referer" to "$mainUrl/"))
        val doc = Jsoup.parse(response.text, matchUrl)
        val title = doc.selectFirst("h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: doc.title().ifBlank { "تفاصيل المباراة" }
        val details = doc.selectFirst(
            ".match-info, .match-details, .entry-content, .post-content, main"
        )?.text()?.trim().orEmpty()

        return newMovieLoadResponse(title, matchUrl, TvType.Movie, matchUrl) {
            this.plot = details.ifBlank { "صفحة المباراة على موقع Koora Live: $matchUrl" }
        }
    }

    // The site page may contain third-party streams. Do not scrape or expose
    // unverified stream URLs; return cleanly instead of the default
    // "An operation is not implemented" exception.
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean = false
}
