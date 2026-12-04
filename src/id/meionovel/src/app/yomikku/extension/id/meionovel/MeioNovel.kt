package app.yomikku.extension.id.meionovel

import android.util.Base64
import app.yomikku.lib.lnfilters.LnFilters
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.network.await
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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * MeioNovel. Ported from LNReader's meionovel plugin: the site left Madara for a Laravel app of its own, keeping the
 * `/novel/<slug>/` and `/novel/<slug>/<chapter>/` URLs, so entries saved by the Madara version still open.
 *
 * A novel page loads its chapter list, 100 to a page, from `POST /baca/daftar` with a token the page embeds. A chapter
 * page loads its text from `POST /baca/isi` with a session-bound token, as `{k, p: [[offset, base64], …]}`: each part
 * XORed with the key `k` from its byte offset on. The list carries hidden `.trap-link` rows to `baca/arsip/…` that
 * flag whoever follows them; they are skipped, never requested.
 */
class MeioNovel : HttpSource() {

    override val name = "MeioNovel"
    override val baseUrl = "https://meionovels.com"
    override val lang = "id"
    override val supportsLatest = true

    private val json = Json { ignoreUnknownKeys = true }

    override fun getFilterList(): FilterList = LnFilters.fromResource(javaClass, "filters.json")

    // Listings

    private fun browseRequest(page: Int, params: List<Pair<String, String>>): Request {
        val url = "$baseUrl/jelajahi".toHttpUrl().newBuilder().apply {
            params.forEach { (key, value) -> addQueryParameter(key, value) }
            addQueryParameter("page", page.toString())
        }.build()
        return GET(url, headers)
    }

    override fun popularMangaRequest(page: Int) = browseRequest(page, listOf("sort" to "populer"))

    override fun popularMangaParse(response: Response) = browseParse(response)

    override fun latestUpdatesRequest(page: Int) = browseRequest(page, listOf("sort" to "terbaru"))

    override fun latestUpdatesParse(response: Response) = browseParse(response)

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        if (query.isNotBlank()) return browseRequest(page, listOf("q" to query.trim()))
        val params = LnFilters.queryParams(filters)
        // "op" says how several genres combine; it means nothing without them.
        return browseRequest(page, params.filter { it.first != "op" || params.any { (key, _) -> key == "genre[]" } })
    }

    override fun searchMangaParse(response: Response) = browseParse(response)

    private fun browseParse(response: Response): MangasPage {
        val document = response.checked()
        val novels = document.select("main article").mapNotNull { card ->
            val link = card.selectFirst("h3 a") ?: return@mapNotNull null
            val path = path(link.absUrl("href")) ?: return@mapNotNull null
            if (!NOVEL_PATH.matches(path)) return@mapNotNull null
            SManga.create().apply {
                url = path
                title = link.text().trim()
                thumbnail_url = card.selectFirst("img")?.absUrl("src")
            }
        }
        val page = response.request.url.queryParameter("page")?.toIntOrNull() ?: 1
        val hasNext = document.select("a[href*=page=]").any { PAGE.find(it.attr("href"))?.groupValues?.get(1) == "${page + 1}" }
        return MangasPage(novels, hasNext)
    }

    // Details

    override fun mangaDetailsRequest(manga: SManga) = GET(baseUrl + novelPath(manga.url), headers)

    override fun mangaDetailsParse(response: Response): SManga {
        val document = response.checked()
        val heading = document.selectFirst("main h1")
        val details = heading?.parent()
        return SManga.create().apply {
            title = heading?.text()?.trim().orEmpty()
            thumbnail_url = document.selectFirst("main img[alt^=Cover]")?.absUrl("src")
            author = details?.select("a[href*=/novel-author/]")?.joinToString { it.text().trim() }?.ifEmpty { null }
            artist = details?.select("a[href*=/novel-artist/]")?.joinToString { it.text().trim() }?.ifEmpty { null }
            genre = details?.select("a[href*=/novel-genre/]")?.joinToString { it.text().trim() }?.ifEmpty { null }
            description = details?.select("p.m-0.mb-3")?.map { it.text().trim() }?.filter { it.isNotEmpty() }
                ?.joinToString("\n\n")?.ifEmpty { null }
            // The badge above the title reads "<type> · <status>".
            status = when (details?.selectFirst("span")?.text()?.substringAfterLast('·')?.trim()?.lowercase()) {
                "berjalan" -> SManga.ONGOING
                "tamat" -> SManga.COMPLETED
                "hiatus" -> SManga.ON_HIATUS
                "dihentikan" -> SManga.CANCELLED
                else -> SManga.UNKNOWN
            }
        }
    }

    // Chapters: each list page is one page load, for its token, and one list request, as the site does it.

    override suspend fun getChapterList(manga: SManga): List<SChapter> {
        val path = novelPath(manga.url)
        val first = chapterPage(path, 1)
        val rest = (2..first.second).flatMap { chapterPage(path, it).first }
        // The site lists oldest first. Volumes number their chapters afresh, so only a list numbered throughout is sorted.
        val chapters = (first.first + rest).distinctBy { it.url }.reversed()
        return if (chapters.all { it.chapter_number >= 0 }) chapters.sortedByDescending { it.chapter_number } else chapters
    }

    private suspend fun chapterPage(path: String, page: Int): Pair<List<SChapter>, Int> {
        val pageUrl = baseUrl + path + if (page == 1) "" else "?page=$page"
        val html = client.newCall(GET(pageUrl, headers)).await().use { it.checked() }.outerHtml()
        val config = CHAPTER_LIST_CONFIG.find(html)?.groupValues?.get(1)
            ?.replace("\\u0022", "\"")?.replace(ESCAPED_SLASH, "/")
            ?.let { runCatching { json.parseToJsonElement(it) as JsonObject }.getOrNull() }
            ?: throw Exception("No chapter list found")
        val listUrl = config.string("url") ?: throw Exception("No chapter list found")
        val body = buildJsonObject {
            config["novel"]?.let { put("novel", it) }
            put("token", config.string("token") ?: throw Exception("No chapter list found"))
            putJsonObject("params") { if (page > 1) put("page", page.toString()) }
        }
        val data = postJson(listUrl, csrf(html), pageUrl, body)
        val list = Jsoup.parse(data.string("html") ?: throw Exception("No chapter list found"), baseUrl)
        val chapters = list.select("[data-chapter-scroll]").flatMap { group ->
            // Light novels group their chapters under a "Volume N" heading, and number them per volume.
            val volume = group.previousElementSibling()?.takeIf { it.tagName() == "h3" }?.selectFirst("span")?.text()?.trim().orEmpty()
            group.select("a[id^=ch-]:not(.trap-link)").mapNotNull { link ->
                val chapterPath = path(link.absUrl("href")) ?: return@mapNotNull null
                if (chapterPath == path || !chapterPath.startsWith(path)) return@mapNotNull null
                val spans = link.children().filter { it.tagName() == "span" }
                val label = spans.getOrNull(0)?.text()?.trim().orEmpty()
                val title = spans.getOrNull(1)?.text()?.trim().orEmpty()
                SChapter.create().apply {
                    url = chapterPath
                    name = listOf(volume, label.ifEmpty { "Chapter" }).filter { it.isNotEmpty() }.joinToString(" ") +
                        if (title.isEmpty()) "" else " - $title"
                    if (volume.isEmpty()) NUMBER.find(label)?.value?.toFloatOrNull()?.let { chapter_number = it }
                    date_upload = link.selectFirst("time[datetime]")?.attr("datetime")
                        ?.let { runCatching { DATE_FORMAT.parse(it.take(19))?.time }.getOrNull() } ?: 0L
                }
            }
        }
        val pages = list.select("nav a[href*=page=]").mapNotNull { PAGE.find(it.attr("href"))?.groupValues?.get(1)?.toIntOrNull() }
            .maxOrNull() ?: 1
        return chapters to maxOf(pages, page)
    }

    override fun chapterListParse(response: Response) = throw UnsupportedOperationException()

    // Text

    override suspend fun getChapterText(chapter: SChapter): String {
        val pageUrl = baseUrl + chapter.url
        val html = client.newCall(GET(pageUrl, headers)).await().use { it.checked() }.outerHtml()
        // A free chapter's page always holds a content token; a coin or Premium chapter's doesn't.
        val token = config(html, "contentToken") ?: throw Exception(LOCKED)
        val contentUrl = config(html, "contentUrl") ?: throw Exception("No chapter text found")
        val chapterId = CHAPTER_ID.find(html)?.groupValues?.get(1)?.toLong() ?: throw Exception("No chapter text found")
        val data = try {
            postJson(contentUrl, csrf(html), pageUrl, buildJsonObject {
                put("chapter", chapterId)
                put("token", token)
            })
        } catch (e: HttpError) {
            if (e.code in 401..403) throw Exception(LOCKED)
            throw e
        }
        val key = data.string("k") ?: throw Exception("No chapter text found")
        val parts = (data["p"] as? JsonArray)?.map { it.jsonArray[0].jsonPrimitive.int to it.jsonArray[1].jsonPrimitive.content }
            ?: throw Exception("No chapter text found")
        return decode(key, parts).ifBlank { throw Exception("No chapter text found") }
    }

    /** The site's reader script decrypts the same way. The parts are joined before UTF-8 decoding, as a character can straddle two. */
    private fun decode(key: String, parts: List<Pair<Int, String>>): String {
        val keyBytes = Base64.decode(key, Base64.DEFAULT)
        val out = java.io.ByteArrayOutputStream()
        for ((offset, chunk) in parts.sortedBy { it.first }) {
            val bytes = Base64.decode(chunk, Base64.DEFAULT)
            for (i in bytes.indices) out.write(bytes[i].toInt() xor keyBytes[(i + offset) % keyBytes.size].toInt())
        }
        return out.toString(Charsets.UTF_8.name())
    }

    // Requests

    private class HttpError(val code: Int, message: String) : Exception(message)

    /** POSTs to one of the site's `/baca/` endpoints the way its own script does. */
    private suspend fun postJson(url: String, csrf: String, referer: String, body: JsonObject): JsonObject {
        val requestHeaders = headersBuilder()
            .set("Accept", "application/json")
            .set("X-CSRF-TOKEN", csrf)
            .set("X-Requested-With", "XMLHttpRequest")
            .set("Referer", referer)
            .set("Origin", baseUrl)
            .build()
        val request = POST(url, requestHeaders, body.toString().toRequestBody(JSON_MEDIA_TYPE))
        return client.newCall(request).await().use { response ->
            val data = runCatching { json.parseToJsonElement(response.body.string()) as? JsonObject }.getOrNull()
            data?.blocked()
            when {
                response.code == 419 -> throw Exception("MeioNovel session expired. Open the site in WebView, then try again.")
                !response.isSuccessful -> throw HttpError(response.code, data?.string("pesan") ?: "HTTP error ${response.code}")
                else -> data ?: throw Exception("Unexpected response from MeioNovel")
            }
        }
    }

    /** The page, unless the site answered with its block notice or an error. */
    private fun Response.checked(): Document {
        val text = body.string()
        runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()?.blocked()
        if (!isSuccessful) throw Exception("HTTP error $code")
        return Jsoup.parse(text, request.url.toString())
    }

    private fun JsonObject.blocked() {
        if (string("kode") == "diblokir") {
            throw Exception("MeioNovel has blocked access for now${string("pesan")?.let { ": \"$it\"" } ?: "."} Wait a while, then open the site in WebView.")
        }
    }

    private fun csrf(html: String) = CSRF.find(html)?.groupValues?.get(1) ?: throw Exception("No CSRF token on the page")

    private fun config(html: String, key: String) =
        Regex("""$key:\s*'([^']*)'""").find(html)?.groupValues?.get(1)?.replace("\\/", "/")?.ifEmpty { null }

    private fun JsonObject.string(key: String) = (get(key) as? JsonElement)?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }

    /** A site URL as a path with a leading slash, or null for another host. */
    private fun path(url: String): String? {
        val parsed = runCatching { url.toHttpUrl() }.getOrNull() ?: return null
        if (parsed.host.removePrefix("www.") != "meionovels.com") return null
        return parsed.encodedPath
    }

    /** Paths saved by the Madara version look like `/novel/<slug>/`; make sure of both slashes. */
    private fun novelPath(url: String) = "/" + url.trim('/') + "/"

    companion object {
        private const val LOCKED = "Chapter not available here; it may be locked on MeioNovel (coins or Premium). Open it in WebView."
        private val JSON_MEDIA_TYPE = "application/json".toMediaType()
        private val NOVEL_PATH = Regex("""^/novel/[^/]+/$""")
        private val PAGE = Regex("""[?&]page=(\d+)""")
        private val NUMBER = Regex("""\d+(?:\.\d+)?""")
        private val CHAPTER_LIST_CONFIG = Regex("""chapterList\(JSON\.parse\('([^']+)'\)\)""")
        private val ESCAPED_SLASH = Regex("""\\+/""")
        private val CHAPTER_ID = Regex("""chapterId:\s*(\d+)""")
        private val CSRF = Regex("""<meta name="csrf-token" content="([^"]+)"""")
        private val DATE_FORMAT = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT)
    }
}
