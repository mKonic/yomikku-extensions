package app.yomikku.extension.en.wtrlab

import kotlinx.coroutines.runBlocking
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class ChapterRequestsTest {
    private var time = 0L
    private val requests = ChapterRequests({ time }, { time += it })

    private fun response(code: Int, retry: String? = null) = Response.Builder()
        .request(Request.Builder().url("https://example.org").build())
        .protocol(Protocol.HTTP_1_1).code(code).message("test").body("".toResponseBody())
        .apply { if (retry != null) header("Retry-After", retry) }
        .build()

    @Test
    fun spacesStartsWithoutDelayingTheFirstRequest() = runBlocking<Unit> {
        requests.fetch { response(200) }.close()
        assertEquals(0L, time)
        requests.fetch { response(200) }.close()
        assertEquals(1_000L, time)
    }

    @Test
    fun refusesQueuedRequestsUntilRetryAfter() {
        for ((retry, wait) in listOf("120" to 120_000L, "Thu, 01 Jan 1970 00:03:00 GMT" to 180_000L, null to 60_000L)) {
            time = 0L
            val queue = ChapterRequests({ time }, { time += it })
            assertThrows(IOException::class.java) { runBlocking { queue.fetch { response(429, retry) } } }
            time = wait - 1
            assertThrows(IOException::class.java) { runBlocking { queue.fetch { error("sent during cooldown") } } }
            time = wait
            runBlocking { queue.fetch { response(200) }.close() }
        }
    }
}
