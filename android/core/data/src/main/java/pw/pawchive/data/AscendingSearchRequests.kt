package pw.pawchive.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import retrofit2.HttpException
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

internal class WorkSearchRateLimited(val retryAfter: String?) : IOException("网站响应 429")

/** Pace requests for one ascending search, including across a cancelled search and its replacement. */
internal class AscendingSearchRequests(private val clock: TimeSource = TimeSource.Monotonic) {
    private val mutex = Mutex()
    private var nextRequest = clock.markNow()

    suspend fun <T> run(request: suspend () -> T): T {
        mutex.lock()
        try {
            var retries = 0
            while (true) {
                val wait = -nextRequest.elapsedNow()
                if (wait.isPositive()) delay(wait)
                var spacingMillis = 1100L
                try {
                    return request()
                } catch (error: Exception) {
                    val retryAfter = when {
                        error is WorkSearchRateLimited -> error.retryAfter
                        error is HttpException && error.code() == 429 -> error.response()?.headers()?.get("Retry-After")
                        else -> throw error
                    }
                    spacingMillis = maxOf(3000L * (retries + 1), retryAfterMillis(retryAfter) ?: 0L)
                    if (retries == 2 || spacingMillis > 15_000L) {
                        throw IOException("网站暂时限制了搜索频率，请稍后重试。", error)
                    }
                    retries++
                } finally {
                    nextRequest = clock.markNow() + spacingMillis.milliseconds
                }
            }
        } finally {
            mutex.unlock()
        }
    }

    private fun retryAfterMillis(value: String?): Long? {
        val raw = value?.trim() ?: return null
        raw.toLongOrNull()?.let { return it.coerceIn(0L, Long.MAX_VALUE / 1000) * 1000 }
        return runCatching {
            ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - System.currentTimeMillis()
        }.getOrNull()
    }
}
