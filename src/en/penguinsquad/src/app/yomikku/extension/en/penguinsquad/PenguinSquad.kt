package app.yomikku.extension.en.penguinsquad

import app.yomikku.lib.lnfilters.LnFilters
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.asJsoup
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.time.OffsetDateTime

/**
 * Penguin Squad. Ported from LNReader's penguinsquad plugin: the site left WordPress Fictioneer for a Next.js app.
 * `/novels` lists every matching novel on one page as `a.group` cards, `/search?q=` likewise. A novel page renders
 * only the first and last ten chapters of a long list; the whole list is in the React Server Components payload the
 * page streams in `self.__next_f.push` calls. Chapter text is in `.reader-content`.
 */
class PenguinSquad : HttpSource() {

    override val name = "Penguin Squad"
    override val baseUrl = "https://penguin-squad.com"
    override val lang = "en"
    override val supportsLatest = true

    private val json = Json { ignoreUnknownKeys = true }

    override fun getFilterList(): FilterList = LnFilters.fromResource(javaClass, "filters.json")

    // Listings: everything on one page

    private fun novelsRequest(params: List<Pair<String, String>>): Request {
        val url = "$baseUrl/novels".toHttpUrl().newBuilder()
            .apply { params.forEach { (key, value) -> addQueryParameter(key, value) } }
            .build()
        return GET(url, headers)
    }

    override fun popularMangaRequest(page: Int) = novelsRequest(listOf("sort" to "trending"))

    override fun popularMangaParse(response: Response) = cardsParse(response)

    // The server sorts by last update without a sort parameter
    override fun latestUpdatesRequest(page: Int) = novelsRequest(emptyList())

    override fun latestUpdatesParse(response: Response) = cardsParse(response)

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        if (query.isNotBlank()) {
            return GET("$baseUrl/search".toHttpUrl().newBuilder().addQueryParameter("q", query.trim()).build(), headers)
        }
        val params = LnFilters.queryParams(filters).mapNotNull { (key, value) ->
            when (key) {
                "tags" -> "tag" to value
                "sort" -> ("sort" to value).takeIf { value != "updated" }
                else -> key to value
            }
        }
        return novelsRequest(params)
    }

    override fun searchMangaParse(response: Response) = cardsParse(response)

    private fun cardsParse(response: Response): MangasPage {
        val novels = response.asJsoup().select("a.group[href^=/novels/]").mapNotNull { card ->
            val path = card.attr("href").substringBefore('?')
            if (!NOVEL_PATH.matches(path)) return@mapNotNull null
            val title = card.selectFirst("h3")?.text()?.trim().orEmpty()
            if (title.isEmpty()) return@mapNotNull null
            SManga.create().apply {
                url = path
                this.title = title
                thumbnail_url = card.selectFirst("img")?.absUrl("src")?.ifEmpty { null }
            }
        }.distinctBy { it.url }
        return MangasPage(novels, false)
    }

    // Details

    override fun mangaDetailsParse(response: Response): SManga {
        val document = response.asJsoup()
        return SManga.create().apply {
            title = document.selectFirst("h1")?.text()?.trim().orEmpty()
            thumbnail_url = document.selectFirst("meta[property=og:image]")?.absUrl("content")?.ifEmpty { null }
                ?: document.selectFirst("img[src*=/covers/]")?.absUrl("src")
            author = document.selectFirst("a[href^=/search?q=]")?.text()?.trim()?.ifEmpty { null }
            description = document.selectFirst("p.line-clamp-10")?.text()?.trim()?.ifEmpty { null }
                ?: document.selectFirst("meta[name=description]")?.attr("content")?.trim()
            genre = document.select("a[href^=/novels?genre=], a[href^=/novels?tag=]")
                .map { it.text().trim() }.filter { it.isNotEmpty() }.distinct().joinToString()
            val badges = document.select("span[data-slot=badge]").map { it.text().trim().lowercase() }
            status = when {
                "completed" in badges -> SManga.COMPLETED
                "ongoing" in badges -> SManga.ONGOING
                "dropped" in badges -> SManga.CANCELLED
                else -> SManga.UNKNOWN
            }
        }
    }

    // Chapters

    override suspend fun getChapterList(manga: SManga): List<SChapter> {
        val html = client.newCall(GET(baseUrl + manga.url, headers)).awaitSuccess().body.string()
        val chapters = flightChapters(html) ?: renderedChapters(Jsoup.parse(html, baseUrl), manga.url)
        return chapters.distinctBy { it.url }.reversed()
    }

    /** The chapters from the flight payload's `{novelSlug, chapters}` object, or null when the page has none. */
    private fun flightChapters(html: String): List<SChapter>? {
        val flight = FLIGHT_PUSH.findAll(html).joinToString("") { json.decodeFromString<String>(it.groupValues[1]) }
        for (line in flight.lineSequence()) {
            if ("\"chapters\":[" !in line) continue
            val row = runCatching { json.parseToJsonElement(line.substringAfter(':')) }.getOrNull() ?: continue
            val payload = findPayload(row) ?: continue
            val novelSlug = (payload["novelSlug"] as JsonPrimitive).content
            val chapters = (payload["chapters"] as JsonArray).mapNotNull { entry ->
                val fields = entry as? JsonObject ?: return@mapNotNull null
                val slug = fields.string("slug") ?: return@mapNotNull null
                chapter(
                    path = "/novels/$novelSlug/$slug",
                    title = fields.string("title").orEmpty(),
                    number = (fields["chapter_number"] as? JsonPrimitive)?.floatOrNull,
                    locked = (fields["premium"] as? JsonPrimitive)?.booleanOrNull == true,
                ).apply {
                    date_upload = fields.string("published_at")
                        ?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() } ?: 0L
                }
            }
            if (chapters.isNotEmpty()) return chapters
        }
        return null
    }

    private fun findPayload(node: JsonElement): JsonObject? = when (node) {
        is JsonObject -> node.takeIf { it["novelSlug"] is JsonPrimitive && it["chapters"] is JsonArray }
            ?: node.values.firstNotNullOfOrNull(::findPayload)
        is JsonArray -> node.firstNotNullOfOrNull(::findPayload)
        else -> null
    }

    /** The chapter links the page renders, all of them for a short list. */
    private fun renderedChapters(document: Document, novelPath: String): List<SChapter> =
        document.select("a[href^=$novelPath/]").map { link ->
            chapter(
                path = link.attr("href"),
                title = link.selectFirst("p")?.text()?.trim().orEmpty(),
                number = link.selectFirst("span")?.text()?.trim()?.toFloatOrNull(),
                locked = link.selectFirst("svg.lucide-lock") != null,
            )
        }

    private fun chapter(path: String, title: String, number: Float?, locked: Boolean) = SChapter.create().apply {
        url = path
        val numberText = number?.toString()?.removeSuffix(".0")
        val base = when {
            title.isEmpty() -> "Chapter ${numberText.orEmpty()}".trim()
            CHAPTER_PREFIX.containsMatchIn(title) || numberText == null -> title
            else -> "Chapter $numberText - $title"
        }
        name = if (locked) "🔒 $base" else base
        if (number != null) chapter_number = number
    }

    private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    override fun chapterListParse(response: Response) = throw UnsupportedOperationException()

    // Text

    override fun chapterTextParse(response: Response): String {
        val document = response.asJsoup()
        if (document.select("h2").any { UNLOCK_HEADING.containsMatchIn(it.text()) }) {
            throw Exception("This chapter is locked. Unlock it on Penguin Squad to read it.")
        }
        val content = document.selectFirst(".reader-content") ?: throw Exception("No chapter text found")
        content.select("script, style").remove()
        content.select("p").filter { it.text().isBlank() && it.selectFirst("img") == null }.forEach { it.remove() }
        return content.html().trim()
    }

    companion object {
        private val NOVEL_PATH = Regex("^/novels/[^/]+$")
        private val CHAPTER_PREFIX = Regex("^(?:chapter|ch\\.?|episode|ep\\.?|prologue|epilogue)\\b", RegexOption.IGNORE_CASE)
        private val UNLOCK_HEADING = Regex("unlock this chapter", RegexOption.IGNORE_CASE)
        private val FLIGHT_PUSH = Regex("""self\.__next_f\.push\(\[1,("(?:[^"\\]|\\.)*")]\)""")
    }
}
