package app.yomikku.multisrc.madara

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MadaraTextTest {
    private fun pick(html: String) = MadaraText.content(Jsoup.parse(html)) { it.select(".promo").remove() }?.id()

    @Test
    fun firstContainerWithTextWins() {
        assertEquals("body", pick("""<div class="text-left" id="body"><p>text</p></div><div class="entry-content" id="other"><p>x</p></div>"""))
    }

    @Test
    fun emptyOrPromoOnlyContainerIsSkipped() {
        val html = """
            <div class="text-left" id="promo"><div class="promo">ad</div></div>
            <div class="reading-content" id="body"><p>text</p></div>
        """
        assertEquals("body", pick(html))
    }

    @Test
    fun imageOnlyChapterCounts() {
        assertEquals("body", pick("""<div class="text-left" id="body"><img src="a.png"></div>"""))
    }

    @Test
    fun rarerLayoutsAreTriedLast() {
        assertEquals("body", pick("""<div class="text-chapter-content" id="body"><p>text</p></div>"""))
    }

    @Test
    fun nothingWithContentIsNull() {
        assertNull(pick("""<div class="text-left"></div>"""))
    }
}
