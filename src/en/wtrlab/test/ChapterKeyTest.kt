package app.yomikku.extension.en.wtrlab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChapterKeyTest {
    private val key = "abcdefghijklmnopqrstuvwxyz012345"

    @Test
    fun readsBothFormsOfTheScript() {
        val direct = """let e=new TextEncoder().encode("$key".slice(0,32));crypto.subtle.importKey("raw",e,{name:"AES-GCM"})"""
        val variable = """let D=new TextEncoder;function f(){let e=D.encode("$key".slice(0,32));return{name:"AES-GCM"}}"""
        assertEquals(key, findChapterKey(direct))
        assertEquals(key, findChapterKey(variable))
    }

    @Test
    fun keepsOnlyTheUsedPartOfALongerKey() {
        assertEquals(key, findChapterKey("""D.encode("${key}more".slice(0,32)),"AES-GCM""""))
    }

    @Test
    fun ignoresOtherScripts() {
        assertNull(findChapterKey("""new TextEncoder().encode("$key")"""))
        assertNull(findChapterKey("""new TextEncoder().encode(e),"AES-GCM""""))
    }
}
