package com.kooralive

import com.lagradost.cloudstream3.*
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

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

    private data class MatchItem(val title: String, val description: String)

    private fun Element.matchItem(): MatchItem? {
        val images = select("img[alt]").map { it.attr("alt").trim() }
            .filter { it.isNotBlank() && it.length < 80 }.distinct()
        val teamNodes = select(
            ".team-name, .team, .event-team, .home-team, .away-team, .right-team, .left-team"
        ).map { it.text().trim() }.filter { it.isNotBlank() }.distinct()
        val teams = if (teamNodes.size >= 2) teamNodes.take(2) else images.take(2)
        if (teams.size < 2) return null

        val allText = text().replace(Regex("\\s+"), " ").trim()
        if (allText.length < 5) return null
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
            description = summary.ifBlank { allText }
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
                element.matchItem()?.let { cards[it.title + it.description] = it }
            }
        if (cards.isEmpty()) {
            doc.select("img[alt]").forEach { image ->
                image.findMatchCard()?.matchItem()?.let {
                    cards[it.title + it.description] = it
                }
            }
        }
        return cards.values.mapIndexed { index, match ->
            val payload = java.net.URLEncoder.encode(
                match.title + "\n" + match.description, "UTF-8"
            )
            newMovieSearchResponse(
                match.title + if (match.description.isNotBlank()) " | " + match.description else "",
                "kooralive-match://$index?$payload",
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
        val raw = url.substringAfter("?", "")
        val decoded = runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }
            .getOrDefault("تفاصيل المباراة")
        val parts = decoded.split("\n", limit = 2)
        return newMovieLoadResponse(
            parts.firstOrNull().orEmpty().ifBlank { "مباراة" }, url, TvType.Movie, url
        ) {
            this.plot = parts.getOrNull(1).orEmpty()
        }
    }
}
