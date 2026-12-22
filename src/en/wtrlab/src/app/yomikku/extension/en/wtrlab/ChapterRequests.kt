package app.yomikku.extension.en.wtrlab

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Response
import java.io.IOException

/** Reader and downloader share the site's limit. Check the previous response before sending the next request. */
internal class ChapterRequests(
    private val now: () -> Long = System::currentTimeMillis,
    private val waitFor: suspend (Long) -> Unit = { delay(it) },
) {
    private val lock = Mutex()
    private var nextStart = 0L
    private var blockedUntil = 0L

    suspend fun fetch(request: suspend () -> Response): Response = lock.withLock {
        val time = now()
        if (time < blockedUntil) limited()
        if (time < nextStart) waitFor(nextStart - time)
        nextStart = now() + 1_000L
        val response = request()
        if (response.code != 429) return@withLock response

        response.use {
            val received = now()
            val seconds = it.header("Retry-After")?.trim()?.toLongOrNull()
            blockedUntil = if (seconds != null && seconds > 0) {
                received + seconds.coerceAtMost((Long.MAX_VALUE - received) / 1_000) * 1_000
            } else {
                it.headers.getDate("Retry-After")?.time?.takeIf { date -> date > received } ?: (received + 60_000L)
            }
        }
        limited()
    }

    private fun limited(): Nothing = throw IOException("WTR-LAB is limiting requests. Try again later.")
}
