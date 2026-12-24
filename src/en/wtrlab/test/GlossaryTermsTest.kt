package app.yomikku.extension.en.wtrlab

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GlossaryTermsTest {
    private fun text(json: String) = glossaryText(Json.parseToJsonElement(json))

    @Test
    fun plainTermIsItsEnglish() = assertEquals("Sect Leader", text("""["Sect Leader", "宗主"]"""))

    @Test
    fun countsAfterTheNamesAreIgnored() = assertEquals("Sect Leader", text("""["Sect Leader", "宗主", 12, null]"""))

    @Test
    fun firstChoiceAndSpellingIsShown() {
        assertEquals("Gojo Satoru", text("""[["Gojo Satoru / Satoru Gojo", "Gojo"], "五条悟", 3]"""))
    }

    @Test
    fun missingEnglishFallsBackToChinese() {
        assertEquals("宗主", text("""[null, "宗主"]"""))
        assertEquals("宗主", text("""[[], "宗主"]"""))
        assertEquals("宗主", text("""[" ", "宗主"]"""))
    }

    @Test
    fun unreadableTermKeepsItsMarker() {
        assertNull(text("[]"))
        assertNull(text("null"))
        assertNull(text("7"))
    }
}
