package io.fulmo.analytics

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueTest {
    @Test
    fun batchesHoldAtMostFiftyEvents() = runTest {
        val h = Harness(backgroundScope)
        repeat(60) { h.engine.screen("/rides/detail") }

        assertEquals(FlushResult.Drained, h.engine.flush(FlushTrigger.Manual))
        val bodies = h.recorded.requests.map { it.json() }
        assertEquals(listOf(50, 10), bodies.map { it["events"]?.jsonArray?.size })
        val ids = h.recorded.requests.map { it.headers["X-Fulmo-Batch-Id"] }
        assertNotEquals(ids[0], ids[1])
        assertEquals(0, h.engine.snapshot().size)
    }

    @Test
    fun aBatchNeverMixesConsentClaims() = runTest {
        val h = Harness(backgroundScope)
        repeat(3) { h.engine.screen("/") }
        h.engine.setConsent(true)
        repeat(2) { h.engine.screen("/rides") }

        h.engine.flush(FlushTrigger.Manual)
        val (first, second) = h.recorded.requests.map { it.json() }
        assertFalse(first.containsKey("consent"))
        assertEquals(3, first["events"]?.jsonArray?.size)
        assertEquals(1, second["consent"]?.jsonObject?.get("a")?.jsonPrimitive?.int)
        assertEquals(3, second["events"]?.jsonArray?.size)
    }

    @Test
    fun capDropsTheOldestEvents() = runTest {
        val h = Harness(backgroundScope)
        val start = h.clock.now
        repeat(510) {
            h.clock.now = start + it
            h.engine.screen("/")
        }
        val state = h.engine.snapshot()
        assertEquals(500, state.size)
        assertEquals(start + 10, state.events.first().event.ts)
    }

    @Test
    fun eventsOlderThanFiftyFiveMinutesAreDeletedUnsent() = runTest {
        val h = Harness(backgroundScope)
        h.engine.screen("/old")
        h.clock.now += 56 * MINUTE_MS
        h.engine.screen("/new")

        h.engine.flush(FlushTrigger.Manual)
        val events = h.recorded.requests.single().json()["events"]?.jsonArray
        assertEquals(1, events?.size)
        assertEquals("/new", events?.get(0)?.jsonObject?.get("path")?.jsonPrimitive?.content)
    }

    @Test
    fun aRetriedBatchKeepsItsIdAndEventsWhenOneExpires() = runTest {
        val h = Harness(backgroundScope)
        h.engine.screen("/old")
        h.clock.now += 10 * MINUTE_MS
        h.engine.screen("/mid")
        h.recorded.responses += HttpResult.Response(503, null, "{}")
        assertEquals(FlushResult.Retrying, h.engine.flush(FlushTrigger.Manual))

        h.clock.now += 46 * MINUTE_MS
        h.engine.screen("/new")
        assertEquals(FlushResult.Drained, h.engine.flush(FlushTrigger.Manual))

        val (first, retry, next) = h.recorded.requests
        assertEquals(first.headers["X-Fulmo-Batch-Id"], retry.headers["X-Fulmo-Batch-Id"])
        val retried =
            retry.json()["events"]?.jsonArray?.map { it.jsonObject["path"]?.jsonPrimitive?.content }
        assertEquals(listOf("/old", "/mid"), retried)
        assertNotEquals(first.headers["X-Fulmo-Batch-Id"], next.headers["X-Fulmo-Batch-Id"])
        assertEquals(1, next.json()["events"]?.jsonArray?.size)
    }

    @Test
    fun aSealedBatchIsDroppedOnlyWhenEveryEventExpired() {
        val now = 1_796_040_000_000L
        val old = now - 56 * MINUTE_MS
        val fresh = QueuedEvent(WireEvent(EventType.PAGE_VIEW, now, "/new"))
        val partly =
            SealedBatch(
                "6f1c2b7e-9d4a-4c1b-8e2f-0a3b5c7d9e11",
                null,
                listOf(WireEvent(EventType.PAGE_VIEW, old, "/a"), fresh.event),
            )
        val kept = QueueState(listOf(fresh), partly).withinLimits(now)
        assertEquals(partly, kept.sealed)

        val expired = partly.copy(events = listOf(WireEvent(EventType.PAGE_VIEW, old, "/a")))
        val dropped = QueueState(listOf(fresh), expired).withinLimits(now)
        assertNull(dropped.sealed)
        assertEquals(listOf(fresh), dropped.events)
    }

    @Test
    fun smallBodiesAreSentPlainLargeOnesGzipped() = runTest {
        val h = Harness(backgroundScope)
        h.engine.screen("/rides/detail", "Ride detail")
        h.engine.flush(FlushTrigger.Manual)
        val small = h.recorded.requests.single()
        assertNull(small.headers["Content-Encoding"])
        assertTrue(small.body.size <= Limits.GZIP_THRESHOLD_BYTES)

        repeat(30) { h.engine.screen("/rides/detail", "Ride detail") }
        h.engine.flush(FlushTrigger.Manual)
        val large = h.recorded.requests.last()
        assertEquals("gzip", large.headers["Content-Encoding"])
        assertEquals(30, large.json()["events"]?.jsonArray?.size)
    }

    @Test
    fun fileStoreRoundTrips() = runTest {
        val dir = Files.createTempDirectory("fulmo").toFile()
        val store = FileQueueStore(File(dir, "queue.json"), Dispatchers.IO, RecordingLogger())
        val state =
            QueueState(
                events =
                    listOf(
                        QueuedEvent(WireEvent(EventType.PAGE_VIEW, 1L, "/"), ConsentClaim(a = 1)),
                    ),
                sealed = SealedBatch("6f1c2b7e-9d4a-4c1b-8e2f-0a3b5c7d9e11", null, emptyList()),
            )
        store.save(state)
        assertEquals(state, store.load())
        dir.deleteRecursively()
    }
}
