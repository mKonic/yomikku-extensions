package app.yomikku.multisrc.madara

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

internal object MadaraText {
    private const val PRIMARY = ".text-left, .text-right, .entry-content, .reading-content"
    private const val FALLBACK = ".c-blog-post > div > div:nth-child(2), .text-content, .text-chapter-content, novel-chapter"

    /**
     * The chapter's body: the first candidate that still holds text or an image once [clean] ran on it, so an empty
     * or promo-only block (which LNReader's Madara template found winning over the real one) is skipped. The usual
     * containers are tried in page order, then the rarer layouts. Null when none has content.
     */
    fun content(document: Document, clean: (Element) -> Unit): Element? =
        (document.select(PRIMARY) + document.select(FALLBACK)).distinct().firstOrNull { candidate ->
            clean(candidate)
            candidate.text().isNotBlank() || candidate.selectFirst("img") != null
        }
}
