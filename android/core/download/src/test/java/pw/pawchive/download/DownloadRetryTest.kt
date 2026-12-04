package pw.pawchive.download

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DownloadRetryTest {
    @Test fun retriesThreeTimesBeforeTheLastFailure() = runBlocking {
        val attempts = mutableListOf<Pair<Int, Boolean>>()
        val waits = mutableListOf<Long>()
        downloadWithRetries(pause = { waits += it }) { index, last ->
            attempts += index to last
            false
        }
        assertEquals(listOf(0 to false, 1 to false, 2 to false, 3 to true), attempts)
        assertEquals(listOf(900L, 1800L, 3600L), waits)
    }

    @Test fun successfulRetryStopsTheLoop() = runBlocking {
        val attempts = mutableListOf<Int>()
        downloadWithRetries(pause = {}) { index, _ -> attempts += index; index == 1 }
        assertEquals(listOf(0, 1), attempts)
    }

    @Test fun cancellationDoesNotStartAnotherAttempt(): Unit = runBlocking {
        var count = 0
        val result = runCatching {
            downloadWithRetries(pause = { throw CancellationException("user cancelled") }) { _, _ ->
                count++
                false
            }
        }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertEquals(1, count)
    }
}
