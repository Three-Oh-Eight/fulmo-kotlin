package io.fulmo.analytics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Contract 7.2 and 8.3 to 8.4 against a real OkHttp stack. */
class HttpStatusTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun TestScope.harness(requiresToken: Boolean = true) =
        Harness(
            backgroundScope,
            transport = OkHttpTransport(OkHttpClient(), Dispatchers.IO),
            endpoint = server.url("/fulmo/app").toString(),
            requiresToken = requiresToken,
        )

    private fun RecordedRequest.sentAt(): Long? =
        body?.utf8()?.let { Json.parseToJsonElement(it).jsonObject["sent_at"]?.jsonPrimitive?.long }

    @Test
    fun accepted202DeletesTheBatchAndSendsContractHeaders() = runTest {
        server.enqueue(MockResponse(code = 202, body = ACCEPTED))
        val h = harness()
        h.engine.screen("/rides/detail", "Ride detail")

        assertEquals(FlushResult.Drained, h.engine.flush(FlushTrigger.Manual))
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/fulmo/app", request.url.encodedPath)
        assertEquals(Harness.USER_AGENT, request.headers["User-Agent"])
        assertEquals("Bearer token-1", request.headers["Authorization"])
        assertTrue(request.headers["Content-Type"].orEmpty().startsWith("application/json"))
        assertTrue(BATCH_ID_REGEX.matches(request.headers["X-Fulmo-Batch-Id"].orEmpty()))
        assertNull(request.headers["Content-Encoding"])
        assertEquals(0, h.engine.snapshot().size)
    }

    @Test
    fun badRequestDropsTheBatch() = runTest {
        server.enqueue(
            MockResponse(code = 400, body = """{"error":"malformed_body","message":"x"}"""),
        )
        val h = harness()
        h.engine.screen("/")

        assertEquals(FlushResult.Drained, h.engine.flush(FlushTrigger.Manual))
        assertEquals(0, h.engine.snapshot().size)
        assertTrue(h.logger.lines.any { it.contains("malformed_body") })
    }

    @Test
    fun unauthorizedRetriesOnceWithANewToken() = runTest {
        server.enqueue(MockResponse(code = 401))
        server.enqueue(MockResponse(code = 202, body = ACCEPTED))
        val h = harness()
        h.tokenQueue.addAll(listOf("old", "new"))
        h.engine.screen("/")

        assertEquals(FlushResult.Drained, h.engine.flush(FlushTrigger.Manual))
        val first = server.takeRequest()
        val second = server.takeRequest()
        assertEquals("Bearer old", first.headers["Authorization"])
        assertEquals("Bearer new", second.headers["Authorization"])
        assertEquals(first.headers["X-Fulmo-Batch-Id"], second.headers["X-Fulmo-Batch-Id"])
        assertEquals(0, h.engine.snapshot().size)
    }

    @Test
    fun forbiddenRetriesOnceWithANewToken() = runTest {
        server.enqueue(MockResponse(code = 403))
        server.enqueue(MockResponse(code = 202, body = ACCEPTED))
        val h = harness()
        h.tokenQueue.addAll(listOf("old", "new"))
        h.engine.screen("/")

        assertEquals(FlushResult.Drained, h.engine.flush(FlushTrigger.Manual))
        assertEquals("Bearer old", server.takeRequest().headers["Authorization"])
        assertEquals("Bearer new", server.takeRequest().headers["Authorization"])
        assertEquals(0, h.engine.snapshot().size)
        assertEquals(0L, h.engine.backoffUntilMillis)
    }

    @Test
    fun unauthorizedWithTheSameTokenKeepsTheBatchAndBacksOff() = runTest {
        server.enqueue(MockResponse(code = 401))
        server.enqueue(MockResponse(code = 401))
        val h = harness()
        h.engine.screen("/")

        assertEquals(FlushResult.Unauthorized, h.engine.flush(FlushTrigger.Manual))
        assertEquals(1, server.requestCount)
        assertEquals(1, h.engine.snapshot().size)
        // Same exponential backoff as transient failures: half of 2 s at the fake random's 0.5.
        assertEquals(h.clock.now + 1_000, h.engine.backoffUntilMillis)

        // The next timer or manual flush waits instead of re-sending the rejected token.
        assertEquals(FlushResult.BackingOff, h.engine.flush(FlushTrigger.Timer))
        assertEquals(FlushResult.BackingOff, h.engine.flush(FlushTrigger.Manual))
        assertEquals(1, server.requestCount)

        h.clock.now += 1_000
        assertEquals(FlushResult.Unauthorized, h.engine.flush(FlushTrigger.Timer))
        assertEquals(2, server.requestCount)
        assertEquals(h.clock.now + 2_000, h.engine.backoffUntilMillis)
        assertEquals(1, h.engine.snapshot().size)
    }

    @Test
    fun forbiddenWithTheSameTokenKeepsTheBatchAndBacksOff() = runTest {
        server.enqueue(MockResponse(code = 403))
        val h = harness()
        h.engine.screen("/")

        assertEquals(FlushResult.Unauthorized, h.engine.flush(FlushTrigger.Manual))
        assertEquals(1, h.engine.snapshot().size)
        assertEquals(h.clock.now + 1_000, h.engine.backoffUntilMillis)
        assertEquals(FlushResult.BackingOff, h.engine.flush(FlushTrigger.Timer))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun backoffAfterUnauthorizedResetsOnSuccess() = runTest {
        server.enqueue(MockResponse(code = 401))
        server.enqueue(MockResponse(code = 202, body = ACCEPTED))
        server.enqueue(MockResponse(code = 503))
        val h = harness()
        h.engine.screen("/")

        assertEquals(FlushResult.Unauthorized, h.engine.flush(FlushTrigger.Manual))
        h.clock.now += 1_000
        assertEquals(FlushResult.Drained, h.engine.flush(FlushTrigger.Timer))
        assertEquals(0L, h.engine.backoffUntilMillis)
        assertEquals(0, h.engine.snapshot().size)

        // The attempt counter restarted: the next failure waits the first step again.
        h.engine.screen("/")
        assertEquals(FlushResult.Retrying, h.engine.flush(FlushTrigger.Manual))
        assertEquals(h.clock.now + 1_000, h.engine.backoffUntilMillis)
    }

    @Test
    fun notFoundDropsAndPausesForAnHour() = runTest {
        server.enqueue(MockResponse(code = 404))
        val h = harness()
        h.engine.screen("/")

        assertEquals(FlushResult.Paused, h.engine.flush(FlushTrigger.Manual))
        assertEquals(0, h.engine.snapshot().size)
        assertEquals(h.clock.now + Limits.PAUSE_AFTER_404_MS, h.engine.pausedUntilMillis)

        h.engine.screen("/")
        assertEquals(FlushResult.Paused, h.engine.flush(FlushTrigger.Background))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun tooManyRequestsWaitsRetryAfterPlusJitter() = runTest {
        server.enqueue(MockResponse.Builder().code(429).addHeader("Retry-After", "7").build())
        val h = harness()
        h.engine.screen("/")

        assertEquals(FlushResult.Retrying, h.engine.flush(FlushTrigger.Manual))
        assertEquals(1, h.engine.snapshot().size)
        // 7 s plus 10 % jitter at the fake random's 0.5.
        assertEquals(h.clock.now + 7_350, h.engine.backoffUntilMillis)
        assertEquals(FlushResult.BackingOff, h.engine.flush(FlushTrigger.Manual))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun serverErrorsBackOffExponentiallyWithJitter() = runTest {
        server.enqueue(MockResponse(code = 503))
        server.enqueue(MockResponse(code = 500))
        val h = harness()
        h.engine.screen("/")

        assertEquals(FlushResult.Retrying, h.engine.flush(FlushTrigger.Manual))
        assertEquals(h.clock.now + 1_000, h.engine.backoffUntilMillis)
        assertEquals(FlushResult.Retrying, h.engine.flush(FlushTrigger.Background))
        assertEquals(h.clock.now + 2_000, h.engine.backoffUntilMillis)
        assertEquals(1, h.engine.snapshot().size)
    }

    @Test
    fun batchIdIsStableAcrossRetriesAndSentAtIsFresh() = runTest {
        server.enqueue(MockResponse(code = 500))
        server.enqueue(MockResponse(code = 202, body = ACCEPTED))
        val h = harness()
        h.engine.screen("/")

        h.engine.flush(FlushTrigger.Manual)
        h.clock.now += 5_000
        assertEquals(FlushResult.Drained, h.engine.flush(FlushTrigger.Background))
        val first = server.takeRequest()
        val second = server.takeRequest()
        assertEquals(first.headers["X-Fulmo-Batch-Id"], second.headers["X-Fulmo-Batch-Id"])
        assertNotEquals(first.sentAt(), second.sentAt())
    }

    @Test
    fun noTokenKeepsTheQueueAndSendsNothing() = runTest {
        val h = harness()
        h.token = null
        h.engine.screen("/")

        assertEquals(FlushResult.NoToken, h.engine.flush(FlushTrigger.Manual))
        assertEquals(0, server.requestCount)
        assertEquals(1, h.engine.snapshot().size)
    }

    @Test
    fun noTokenNeededSendsWithoutAuthorization() = runTest {
        server.enqueue(MockResponse(code = 202, body = ACCEPTED))
        val h = harness(requiresToken = false)
        h.token = null
        h.engine.screen("/")

        assertEquals(FlushResult.Drained, h.engine.flush(FlushTrigger.Manual))
        assertNull(server.takeRequest().headers["Authorization"])
    }

    private companion object {
        const val ACCEPTED = """{"accepted":1,"discarded":0,"rejected":[],"rejected_count":0}"""
    }
}
