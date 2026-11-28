package app.yomikku.extension.en.bailiantales

import app.yomikku.lib.lnfilters.LnFilters
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.asJsoup
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.jsoup.nodes.Comment
import org.jsoup.nodes.Document
import org.jsoup.nodes.Node
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * BaiLianTales. Ported from LNReader's BaiLianTales plugin: the site left Madara for its own "jormuntl" WordPress
 * theme. Listings are `/novel/page/<n>/` cards, search is `/page/<n>/?s=`, a novel's table of contents shows 50
 * chapters per page (`?toc_page=<n>`) and premium chapters render a login overlay instead of their text.
 */
class BaiLianTales : HttpSource() {

    override val name = "BaiLianTales"
    override val baseUrl = "https://bailiantales.com"
    override val lang = "en"
    override val supportsLatest = true

    override fun getFilterList(): FilterList = LnFilters.fromResource(javaClass, "filters.json")

    // Listings

    private fun listingRequest(page: Int, params: List<Pair<String, String>>): Request {
        val url = "$baseUrl/novel/page/$page/".toHttpUrl().newBuilder()
            .apply { params.forEach { (key, value) -> addQueryParameter(key, value) } }
            .build()
        return GET(url, headers)
    }

    override fun popularMangaRequest(page: Int) = listingRequest(page, listOf("orderby" to "date"))

    override fun popularMangaParse(response: Response) = cardsParse(response, "article.novel-card")

    override fun latestUpdatesRequest(page: Int) = listingRequest(page, listOf("orderby" to "updated"))

    override fun latestUpdatesParse(response: Response) = cardsParse(response, "article.novel-card")

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        if (query.isNotBlank()) {
            val url = "$baseUrl/page/$page/".toHttpUrl().newBuilder().addQueryParameter("s", query.trim()).build()
            return GET(url, headers)
        }
        val params = LnFilters.queryParams(filters).map { (key, value) ->
            when (key) {
                "sort" -> "orderby" to value
                "genres" -> "genre[]" to value
                else -> key to value
            }
        }
        return listingRequest(page, params)
    }

    override fun searchMangaParse(response: Response): MangasPage {
        val isSearch = response.request.url.queryParameter("s") != null
        return cardsParse(response, if (isSearch) "#jt-search-results article" else "article.novel-card")
    }

    private fun cardsParse(response: Response, cardSelector: String): MangasPage {
        // Paging past the last page is a 404, which ends the list
        if (response.code == 404) return MangasPage(emptyList(), false)
        val document = response.asJsoup()
        val novels = document.select(cardSelector).mapNotNull { card ->
            val link = card.selectFirst("h3 a") ?: return@mapNotNull null
            val path = link.absUrl("href").removePrefix(baseUrl)
            // Search also lists chapters and other posts
            if (!NOVEL_PATH.matches(path)) return@mapNotNull null
            SManga.create().apply {
                url = path
                title = link.text().trim()
                thumbnail_url = card.selectFirst("img")?.absUrl("src")
            }
        }
        val page = PAGE_NUMBER.find(response.request.url.encodedPath)?.groupValues?.get(1)?.toIntOrNull() ?: 1
        val hasNext = document.selectFirst("a[href*=/page/${page + 1}/]") != null
        return MangasPage(novels, hasNext)
    }

    // Details

    override fun mangaDetailsParse(response: Response): SManga {
        val document = response.asJsoup()
        return SManga.create().apply {
            title = document.selectFirst(".jt-novel-details h1")?.text()?.trim().orEmpty()
            thumbnail_url = document.selectFirst(".novel-hero img.wp-post-image")?.absUrl("src")
            description = document.select(".jt-hero-synopsis p").map { it.text().trim() }
                .filter { it.isNotEmpty() && !SYNOPSIS_HEADING.matches(it) }
                .joinToString("\n\n")
                .ifEmpty { null }
            genre = document.select(".jt-novel-details a.genre-tag").joinToString { it.text().trim() }
            status = when (document.selectFirst(".jt-novel-details .status-badge")?.text()?.trim()?.lowercase()) {
                "ongoing" -> SManga.ONGOING
                "completed" -> SManga.COMPLETED
                "hiatus" -> SManga.ON_HIATUS
                else -> SManga.UNKNOWN
            }
        }
    }

    // Chapters

    override suspend fun getChapterList(manga: SManga): List<SChapter> {
        val first = client.newCall(GET(baseUrl + manga.url, headers)).awaitSuccess().asJsoup()
        val chapters = parseChapters(first).toMutableList()
        val tocPages = first.select("#novel-toc .jt-page-jump option").size
        for (page in 2..tocPages) {
            val url = (baseUrl + manga.url).toHttpUrl().newBuilder().addQueryParameter("toc_page", "$page").build()
            chapters += parseChapters(client.newCall(GET(url, headers)).awaitSuccess().asJsoup())
        }
        // The table of contents runs oldest first
        return chapters.distinctBy { it.url }
            .mapIndexed { index, chapter -> chapter.apply { chapter_number = (index + 1).toFloat() } }
            .reversed()
    }

    private fun parseChapters(document: Document): List<SChapter> =
        document.select("#novel-toc .chapter-item-improved").mapNotNull { item ->
            val link = item.selectFirst("a") ?: return@mapNotNull null
            val title = item.selectFirst(".jt-toc-title")?.text()?.trim().orEmpty()
            val locked = item.selectFirst("[data-jt-unlock]") != null
            SChapter.create().apply {
                url = link.absUrl("href").removePrefix(baseUrl)
                name = if (locked) "🔒 $title" else title
                date_upload = item.selectFirst(".jt-toc-date")?.text()?.trim()
                    ?.let { runCatching { LocalDate.parse(it, DATE_FORMAT) }.getOrNull() }
                    ?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli() ?: 0L
            }
        }

    override fun chapterListParse(response: Response) = throw UnsupportedOperationException()

    // Text

    override fun chapterTextParse(response: Response): String {
        val document = response.asJsoup()
        if (document.selectFirst(".locked-chapter-overlay") != null) {
            throw Exception("This chapter is locked. Unlock it on BaiLianTales to read it.")
        }
        val content = document.selectFirst(".chapter-content") ?: throw Exception("No chapter text found")
        // Hidden anti-copy watermarks ("[bailiantales.com]") sprinkled through the text, as spans and comments
        content.select("script, style, .sr-only, .watermark-hidden, [data-watermark], [aria-hidden=true]").remove()
        content.select("[style]").filter { HIDDEN_STYLE.containsMatchIn(it.attr("style")) }.forEach { it.remove() }
        removeComments(content)
        return content.html()
    }

    private fun removeComments(node: Node) {
        node.childNodes().toList().forEach { child ->
            if (child is Comment) child.remove() else removeComments(child)
        }
    }

    companion object {
        private val DATE_FORMAT = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH)
        private val NOVEL_PATH = Regex("^/novel/[^/]+/$")
        private val PAGE_NUMBER = Regex("/page/(\\d+)/")
        private val SYNOPSIS_HEADING = Regex("^synopsis:?$", RegexOption.IGNORE_CASE)
        private val HIDDEN_STYLE = Regex("display\\s*:\\s*none|font-size\\s*:\\s*0(?![.\\d])", RegexOption.IGNORE_CASE)
    }
}
