package app.yomikku.extension.en.royalroad

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/**
 * Reads Royal Road's pages in both of its designs. "Redesign" on the site sets a cookie that lasts a year, and the
 * app shares cookies between its WebView and the extensions, so pressing it there switches these pages too.
 */
internal object RoyalRoadPages {
    class Novel(val path: String, val title: String, val cover: String?)

    class Details(
        val title: String,
        val author: String?,
        val cover: String?,
        val genres: List<String>,
        val description: String?,
        val labels: List<String>,
    )

    fun novels(document: Document): List<Novel> {
        val novels = document.select(".fiction-list-item, .fiction-card-expanded").mapNotNull { item ->
            val link = item.selectFirst(".fiction-title a[href], h2 a[href^='/fiction/']") ?: return@mapNotNull null
            Novel(
                // The redesign's links end in "?utm_source=search", which would make another novel of the same one
                path = link.attr("href").substringBefore('?'),
                title = link.text().trim(),
                cover = item.selectFirst("img")?.absUrl("src"),
            )
        }
        if (novels.isEmpty() && NO_RESULTS !in document.text()) throw Exception("Royal Road sent an unknown page")
        return novels
    }

    fun hasPage(document: Document, page: Int): Boolean {
        val query = Regex("""[?&]page=$page(?:&|$)""")
        return document.select("a[href*='page=']").any { query.containsMatchIn(it.attr("href")) }
    }

    fun details(document: Document): Details {
        val heading = document.selectFirst("h1") ?: throw Exception("Royal Road sent an unknown page")
        return Details(
            title = heading.text().trim(),
            author = (document.selectFirst(".fic-header $PROFILE") ?: document.firstAfter(heading, PROFILE))
                ?.text()?.trim(),
            cover = document.selectFirst("img.thumbnail, img[data-type=cover]")?.absUrl("src"),
            genres = document.select("span.tags a").ifEmpty { document.select("a[href^='/fictions/search?tagsAdd=']") }
                .map { it.text().trim() }.distinct(),
            description = description(document),
            labels = document.select(".fiction-info span.label-sm").ifEmpty { badges(document) }
                .map { it.ownText().trim().uppercase() },
        )
    }

    /** The redesign has no class for the status, only a row of badges that starts with the kind of fiction. */
    private fun badges(document: Document): List<Element> = document.select("span")
        .firstOrNull { it.ownText().trim() in KINDS }
        ?.parent()?.select("span")
        .orEmpty()

    private fun description(document: Document): String? {
        val summary = document.selectFirst("div.description")
            ?: document.selectFirst(":containsOwn(About Fiction)")
                ?.let { document.firstAfter(it, "[data-rr-show-more-content]") }
            ?: return null
        return summary.select("p").map { it.wholeText().trim() }.filter { it.isNotEmpty() }
            .ifEmpty { listOf(summary.text().trim()) }
            .joinToString("\n\n")
    }

    fun chapterText(document: Document): String {
        // Paragraphs of a class the page hides with its own stylesheet say the chapter was stolen from Royal Road.
        val hidden = document.select("style").mapNotNull { HIDDEN_CLASS.find(it.data())?.groupValues?.get(1) }
        val content = document.selectFirst(".chapter-content") ?: throw Exception("No chapter text found")
        hidden.forEach { document.select(".$it").remove() }
        // Author notes come before or after the chapter; keep them where they are, set apart.
        val parts = document.select(".author-note-portlet, .author-note-card, .chapter-content").map { part ->
            if (part === content) {
                part.html()
            } else {
                part.select(".portlet-title").remove()
                "<blockquote>${part.selectFirst(".portlet-body, .author-note")?.html() ?: part.html()}</blockquote>"
            }
        }
        return parts.filter { it.isNotBlank() }.joinToString("<hr>")
    }

    /** The first match of [query] that comes after [element] in the page. */
    private fun Document.firstAfter(element: Element, query: String): Element? {
        val matches = select(query).toSet()
        return allElements.dropWhile { it !== element }.drop(1).firstOrNull { it in matches }
    }

    private const val PROFILE = "a[href^='/profile/']"

    // Both designs say this when a search has no matches or no more pages
    private const val NO_RESULTS = "No results matching these criteria were found"
    private val KINDS = setOf("Original", "Fan Fiction")
    private val HIDDEN_CLASS = Regex("""\.([\w-]+)\s*\{[^}]*display:\s*none""")
}
