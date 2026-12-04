package app.yomikku.extension.en.wuxiaworldsite

import app.yomikku.lib.lnfilters.LnFilters
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.asJsoup
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * WuxiaWorld.Site. Ported from LNReader's wuxiaworldsite plugin (open PR #2969): the site left Madara for a Next.js
 * app, and its pages carry their data in the React Server Components stream (`self.__next_f.push` chunks).
 * Lists are `/novels-list` (20 a page), latest is `/latest-updates`, a novel's chapters are `/novel/<slug>/chapters`
 * (40 a page). Entries saved by the Madara version, `/novel/<slug>/`, still open.
 */
class WuxiaWorldSite : HttpSource() {

    override val name = "WuxiaWorld.Site"
    override val baseUrl = "https://wuxiaworld.site"
    override val lang = "en"
    override val supportsLatest = true

    private val json = Json { ignoreUnknownKeys = true }

    override fun getFilterList(): FilterList = LnFilters.fromResource(javaClass, "filters.json")

    // Listings

    private fun listRequest(page: Int, params: List<Pair<String, String>>): Request {
        val url = "$baseUrl/novels-list".toHttpUrl().newBuilder().apply {
            params.forEach { (key, value) -> addQueryParameter(key, value) }
            if (page > 1) addQueryParameter("page", page.toString())
        }.build()
        return GET(url, headers)
    }

    override fun popularMangaRequest(page: Int) = listRequest(page, listOf("sortBy" to "rating", "sortOrder" to "desc"))

    override fun popularMangaParse(response: Response) = novelsParse(response, "novels")

    override fun latestUpdatesRequest(page: Int) = GET("$baseUrl/latest-updates" + if (page > 1) "?page=$page" else "", headers)

    override fun latestUpdatesParse(response: Response) = novelsParse(response, "updates")

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        if (query.isNotBlank()) return listRequest(page, listOf("search" to query.trim()))
        val params = mutableListOf<Pair<String, String>>()
        for (filter in filters) {
            when (filter) {
                is LnFilters.Picker -> if (filter.key == "sort") {
                    val (by, order) = filter.selected.ifEmpty { "rating-desc" }.split('-').let { it[0] to it.getOrElse(1) { "desc" } }
                    params += "sortBy" to by
                    params += "sortOrder" to order
                }
                // The site takes every chosen value of a group, comma-separated.
                is LnFilters.CheckboxGroup -> filter.state.filter { it.state }.map { it.value }
                    .takeIf { it.isNotEmpty() }?.let { params += filter.key to it.joinToString(",") }
                else -> {}
            }
        }
        return listRequest(page, params)
    }

    override fun searchMangaParse(response: Response) = novelsParse(response, "novels")

    private fun novelsParse(response: Response, key: String): MangasPage {
        val stream = flight(response.body.string())
        val entries = valueOf(stream, key) as? JsonArray ?: throw Exception("The site's layout changed: no \"$key\" in the list")
        val novels = entries.mapNotNull { entry ->
            // Latest updates wrap each novel in an update.
            val novel = (entry as? JsonObject)?.let { it["novel"] as? JsonObject ?: it } ?: return@mapNotNull null
            val slug = novel.string("slug") ?: return@mapNotNull null
            SManga.create().apply {
                url = "/novel/$slug"
                title = novel.string("title")?.trim().orEmpty()
                thumbnail_url = cover(novel.string("coverImage"))
            }
        }.distinctBy { it.url }
        val page = response.request.url.queryParameter("page")?.toIntOrNull() ?: 1
        val pages = (valueOf(stream, "totalPages") as? JsonPrimitive)?.intOrNull ?: 1
        return MangasPage(novels, page < pages)
    }

    /** Covers on the CDN run to 1.5 MB; the site's own resizer serves them at about 50 KB. */
    private fun cover(url: String?) = url?.let {
        "$baseUrl/_next/image".toHttpUrl().newBuilder().addQueryParameter("url", it)
            .addQueryParameter("w", "384").addQueryParameter("q", "75").build().toString()
    }

    // Details

    override fun mangaDetailsRequest(manga: SManga) = GET(baseUrl + novelPath(manga.url), headers)

    override fun mangaDetailsParse(response: Response): SManga {
        val html = response.body.string()
        val document = Jsoup.parse(html, baseUrl)
        val stream = flight(html)
        val heading = document.selectFirst("h1")
        return SManga.create().apply {
            title = heading?.text()?.trim().orEmpty()
            thumbnail_url = cover(document.selectFirst("meta[property=og:image]")?.attr("content")?.ifEmpty { null })
            description = text(stream, valueOf(stream, "description"))?.trim()?.ifEmpty { null }
            author = document.select("a[href*=/novels-list?author=]").map { it.text().trim() }.filter { it.isNotEmpty() }
                .distinct().joinToString().ifEmpty { null }
            genre = document.select("a[href*=/novels-list?genre=]").map { it.text().trim() }.filter { it.isNotEmpty() }
                .distinct().joinToString().ifEmpty { null }
            val badge = heading?.closest("div")?.parent()?.selectFirst("[data-slot=badge]")?.text()?.trim()?.uppercase()
            status = when (badge) {
                "ONGOING" -> SManga.ONGOING
                "COMPLETED" -> SManga.COMPLETED
                "HIATUS" -> SManga.ON_HIATUS
                "CANCELLED" -> SManga.CANCELLED
                else -> SManga.UNKNOWN
            }
        }
    }

    // Chapters: the first list page gives the page count, and the rest come a few at a time.

    override suspend fun getChapterList(manga: SManga): List<SChapter> {
        val path = novelPath(manga.url)
        val first = flight(listPage(path, 1))
        val pages = ((valueOf(first, "totalPages") as? JsonPrimitive)?.intOrNull ?: 1).coerceIn(1, MAX_LIST_PAGES)
        val permits = Semaphore(PARALLEL_PAGES)
        val rest = coroutineScope {
            (2..pages).map { page -> async { permits.withPermit { flight(listPage(path, page)) } } }.awaitAll()
        }
        return (listOf(first) + rest).flatMapIndexed { index, stream ->
            val list = valueOf(stream, "chapters") as? JsonArray
                ?: throw Exception("The site's layout changed: no chapters on list page ${index + 1}")
            list.mapNotNull { entry ->
                val chapter = entry as? JsonObject ?: return@mapNotNull null
                val slug = chapter.string("slug") ?: return@mapNotNull null
                val number = (chapter["chapterNumber"] as? JsonPrimitive)?.floatOrNull
                SChapter.create().apply {
                    url = "$path/$slug"
                    name = chapter.string("title")?.trim()?.ifEmpty { null } ?: "Chapter ${chapter.string("displayChapterNumber") ?: number}"
                    number?.let { chapter_number = it }
                    date_upload = chapter.string("createdAt")?.removePrefix("\$D")
                        ?.let { runCatching { DATE_FORMAT.parse(it.take(19))?.time }.getOrNull() } ?: 0L
                }
            }
        }.distinctBy { it.url }.sortedByDescending { it.chapter_number }
    }

    private suspend fun listPage(path: String, page: Int): String =
        client.newCall(GET("$baseUrl$path/chapters" + if (page > 1) "?page=$page" else "", headers)).awaitSuccess()
            .use { it.body.string() }

    override fun chapterListParse(response: Response) = throw UnsupportedOperationException()

    // Text

    override fun chapterTextParse(response: Response): String {
        val content = response.asJsoup().selectFirst("div.content-rendered") ?: throw Exception("No chapter text found")
        content.select("script, style, noscript, ins, iframe, button, form").remove()
        return content.html()
    }

    // The server components stream

    /** The page's stream, as one string. */
    private fun flight(html: String) = FLIGHT_PUSH.findAll(html).joinToString("") { json.decodeFromString<String>(it.groupValues[1]) }

    /** The JSON value after the first `"key":` in the stream. */
    private fun valueOf(stream: String, key: String): JsonElement? {
        val tag = "\"$key\":"
        val start = stream.indexOf(tag).takeIf { it >= 0 }?.plus(tag.length) ?: return null
        val open = stream.getOrNull(start) ?: return null
        if (open != '[' && open != '{') {
            val scalar = SCALAR.find(stream.substring(start, minOf(stream.length, start + 4096)))?.value ?: return null
            return runCatching { json.parseToJsonElement(scalar) }.getOrNull()
        }
        val close = if (open == '[') ']' else '}'
        var depth = 0
        var inString = false
        var i = start
        while (i < stream.length) {
            val c = stream[i]
            if (inString) {
                if (c == '\\') i++ else if (c == '"') inString = false
            } else if (c == '"') {
                inString = true
            } else if (c == open) {
                depth++
            } else if (c == close && --depth == 0) {
                return runCatching { json.parseToJsonElement(stream.substring(start, i + 1)) }.getOrNull()
            }
            i++
        }
        return null
    }

    /**
     * A string of the stream. "$$…" is a literal "$…", and "$<id>" a long string sent as its own text row,
     * `\n<id>:T<UTF-8 byte length in hex>,<text>`.
     */
    private fun text(stream: String, value: JsonElement?): String? {
        val string = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        if (!string.startsWith('$')) return string
        if (string.startsWith("$$")) return string.substring(1)
        val id = TEXT_REF.matchEntire(string)?.groupValues?.get(1) ?: return null
        val row = "\n$id:T"
        val at = stream.indexOf(row).takeIf { it >= 0 } ?: return null
        val head = TEXT_HEAD.find(stream.substring(at + row.length, minOf(stream.length, at + row.length + 16))) ?: return null
        var bytes = head.groupValues[1].toInt(16)
        val begin = at + row.length + head.value.length
        var end = begin
        while (bytes > 0 && end < stream.length) {
            val c = stream[end]
            val high = Character.isHighSurrogate(c)
            bytes -= when {
                c.code < 0x80 -> 1
                c.code < 0x800 -> 2
                high -> 4
                else -> 3
            }
            end += if (high) 2 else 1
        }
        return stream.substring(begin, minOf(end, stream.length))
    }

    private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull

    /** Madara paths looked like `/novel/<slug>/`. */
    private fun novelPath(url: String) = "/" + url.trim('/')

    companion object {
        private const val PARALLEL_PAGES = 4
        private const val MAX_LIST_PAGES = 1000
        private val FLIGHT_PUSH = Regex("""self\.__next_f\.push\(\[1,("(?:[^"\\]|\\.)*")\]\)""")
        private val SCALAR = Regex("""^("(?:[^"\\]|\\.)*"|-?\d+(?:\.\d+)?|true|false|null)""")
        private val TEXT_REF = Regex("""\$([0-9a-f]+)""")
        private val TEXT_HEAD = Regex("""^([0-9a-f]+),""")
        private val DATE_FORMAT = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
    }
}
