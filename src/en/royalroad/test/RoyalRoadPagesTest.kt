package app.yomikku.extension.en.royalroad

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The markup is cut down from the pages Royal Road sent in both designs on 2026-12-24. */
class RoyalRoadPagesTest {
    private fun page(html: String) = Jsoup.parse(html, "https://www.royalroad.com/")

    private val oldList = """<div class="fiction-list-item row"><figure><a href="/fiction/1/a-book"><img src="/a.webp"></a></figure>
        <h2 class="fiction-title"><a href="/fiction/1/a-book">A Book</a></h2></div>
        <ul class="pagination"><li><a href="/fictions/search?page=3&amp;orderBy=popularity">3</a></li></ul>"""

    private val newList = """<div class="fiction-card-expanded"><a href="/fiction/1/a-book?utm_source=search&amp;utm_medium=x">
        <img data-type="cover" src="/a.webp"></a><a href="/fiction/1/a-book?utm_source=search"><img src="/a.webp"></a>
        <h2><a href="/fiction/1/a-book?utm_source=search">A Book</a></h2><a href="/profile/9">by Someone</a></div>
        <a data-rr-paginate-page href="https://www.royalroad.com/fictions/search?orderBy=popularity&amp;page=3">3</a>"""

    private val oldNovel = """<a href="/profile/1">Me</a><div class="fic-header"><img class="thumbnail" src="/a.webp"><h1>A Book</h1>
        <a href="/profile/9">Someone</a></div><div class="fiction-info"><span class="label label-sm">Original</span>
        <span class="label label-sm"> COMPLETED </span><span class="tags"><a href="/fictions/search?tagsAdd=loop">Time Loop</a>
        <a href="/fictions/search?tagsAdd=magic">Magic</a></span>
        <div class="description"><div class="hidden-content"><p>First.</p><p>Second.</p></div></div></div>"""

    private val newNovel = """<a href="/profile/1">Me</a><img data-type="cover" src="/a.webp"><h1>A Book</h1><span>by</span>
        <a href="/profile/9">Someone</a><div><span class="rounded-full">Original</span>
        <div><span class="rounded-full">Completed <i></i></span></div></div>
        <a href="/fictions/search?tagsAdd=loop">Time Loop</a><a href="/fictions/search?tagsAdd=magic">Magic</a>
        <div data-rr-accordion-trigger><div><i></i>About Fiction</div></div>
        <div><div data-rr-show-more-content><p>First.</p><p>Second.</p></div></div>
        <div>Reviews</div><img data-type="cover" src="/other.webp"><div data-rr-show-more-content><p>A review.</p></div>"""

    @Test
    fun bothDesignsListTheSameNovel() {
        for (html in listOf(oldList, newList)) {
            val novel = RoyalRoadPages.novels(page(html)).single()
            assertEquals("/fiction/1/a-book", novel.path)
            assertEquals("A Book", novel.title)
            assertEquals("https://www.royalroad.com/a.webp", novel.cover)
            assertTrue(RoyalRoadPages.hasPage(page(html), 3))
            assertFalse(RoyalRoadPages.hasPage(page(html), 4))
        }
    }

    @Test
    fun onlyASearchWithoutMatchesIsEmpty() {
        val empty = page("<p>No results matching these criteria were found. Try again.</p>")
        assertTrue(RoyalRoadPages.novels(empty).isEmpty())
        assertThrows(Exception::class.java) { RoyalRoadPages.novels(page("<h1>Be right back</h1>")) }
    }

    @Test
    fun bothDesignsGiveTheSameDetails() {
        for (html in listOf(oldNovel, newNovel)) {
            val details = RoyalRoadPages.details(page(html))
            assertEquals("A Book", details.title)
            assertEquals("Someone", details.author)
            assertEquals("https://www.royalroad.com/a.webp", details.cover)
            assertEquals(listOf("Time Loop", "Magic"), details.genres)
            assertEquals("First.\n\nSecond.", details.description)
            assertEquals(listOf("ORIGINAL", "COMPLETED"), details.labels)
        }
    }

    @Test
    fun chapterKeepsNotesAndDropsHiddenParagraphs() {
        val style = "<style>\n .x1{\n display: none;\n }</style>"
        val text = """<p>Text.</p><p class="x1">Stolen.</p>"""
        val old = """$style<div class="chapter-inner chapter-content">$text</div><div class="portlet author-note-portlet">
            <div class="portlet-title">Note</div><div class="portlet-body author-note"><p>A note.</p></div></div>"""
        val new = """$style<div class="chapter-inner chapter-content text-on-surface">$text</div>
            <div class="author-note-card p-4"><div>Note</div><div class="author-note"><p>A note.</p></div></div>"""
        for (html in listOf(old, new)) {
            assertEquals("<p>Text.</p><hr><blockquote><p>A note.</p></blockquote>", RoyalRoadPages.chapterText(page(html)))
        }
    }
}
