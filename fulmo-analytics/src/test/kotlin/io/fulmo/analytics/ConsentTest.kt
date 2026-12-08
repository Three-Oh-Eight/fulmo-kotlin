package io.fulmo.analytics

import app.cash.turbine.test
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConsentTest {
    @Test
    fun tier0EventsCarryNoIdsAndNoInstallIdIsStored() = runTest {
        val h = Harness(backgroundScope)
        h.engine.onForeground()
        h.engine.screen("/rides/detail", "Ride detail")
        h.engine.event("ride_saved", mapOf("kind" to "enduro"))

        val state = h.engine.snapshot()
        assertEquals(1, state.size)
        val queued = state.events.single()
        assertEquals(EventType.PAGE_VIEW, queued.event.type)
        assertNull(queued.event.sid)
        assertNull(queued.event.tid)
        assertNull(queued.consent)
        assertNull(h.installIds.tid)
    }

    @Test
    fun grantCreatesInstallIdAndAppOpen() = runTest {
        val h = Harness(backgroundScope)
        h.engine.setConsent(true)
        h.engine.screen("/rides/detail")

        val tid = h.installIds.tid
        assertTrue(TID_REGEX.matches(tid.orEmpty()))
        val events = h.engine.snapshot().events
        assertEquals(listOf(EventType.EVENT, EventType.PAGE_VIEW), events.map { it.event.type })
        assertEquals(EventRules.APP_OPEN, events[0].event.evt?.name)
        assertTrue(events[0].event.evt?.props?.get("cold")?.jsonPrimitive?.boolean == true)
        val sid = events[0].event.sid
        assertTrue(BATCH_ID_REGEX.matches(sid.orEmpty()))
        events.forEach {
            assertEquals(sid, it.event.sid)
            assertEquals(tid, it.event.tid)
            assertEquals(ConsentClaim(a = 1), it.consent)
        }
    }

    @Test
    fun withdrawalDeletesInstallIdAndIdentifiedEvents() = runTest {
        val h = Harness(backgroundScope)
        h.engine.screen("/")
        h.engine.setConsent(true)
        h.engine.screen("/rides/detail")
        h.engine.event("ride_saved")
        val firstTid = h.installIds.tid

        h.engine.setConsent(false)
        assertNull(h.installIds.tid)
        val remaining = h.engine.snapshot().events
        assertEquals(1, remaining.size)
        assertTrue(remaining.none { it.event.carriesIdentity })

        h.engine.screen("/settings")
        val after = h.engine.snapshot().events.last()
        assertNull(after.event.sid)
        assertEquals(ConsentClaim(a = 0), after.consent)

        h.engine.setConsent(true)
        assertNotNull(h.installIds.tid)
        assertNotEquals(firstTid, h.installIds.tid)
    }

    @Test
    fun withdrawalDuringTokenFetchStopsTheSealedBatch() = runTest {
        val h = Harness(backgroundScope)
        h.engine.setConsent(true)
        h.engine.screen("/rides/detail")
        h.onTokenRequest = { call -> if (call == 1) h.engine.setConsent(false) }

        assertEquals(FlushResult.Drained, h.engine.flush(FlushTrigger.Manual))
        assertTrue(h.recorded.requests.isEmpty())
        assertEquals(0, h.engine.snapshot().size)
    }

    @Test
    fun withdrawalDuringReauthStopsTheRetry() = runTest {
        val h = Harness(backgroundScope)
        h.engine.setConsent(true)
        h.engine.screen("/rides/detail")
        h.recorded.responses += HttpResult.Response(401, null, "{}")
        h.tokenQueue += listOf("token-1", "token-2")
        h.onTokenRequest = { call -> if (call == 2) h.engine.setConsent(false) }

        assertEquals(FlushResult.Drained, h.engine.flush(FlushTrigger.Manual))
        assertEquals(1, h.recorded.requests.size)
        assertEquals(0, h.engine.snapshot().size)
    }

    @Test
    fun grantSurvivesRestartThroughStoredInstallId() = runTest {
        val h = Harness(backgroundScope)
        h.installIds.tid = "a3f09c41d27e6b85"
        h.engine.onForeground()
        val open = h.engine.snapshot().events.single()
        assertEquals(EventRules.APP_OPEN, open.event.evt?.name)
        assertEquals("a3f09c41d27e6b85", open.event.tid)
    }

    @Test
    fun sessionRenewsOnlyAfterThirtyMinutesInBackground() = runTest {
        val h = Harness(backgroundScope)
        h.engine.setConsent(true)
        h.engine.onBackground()
        h.clock.now += 20 * MINUTE_MS
        h.engine.onForeground()
        h.engine.onBackground()
        h.clock.now += 31 * MINUTE_MS
        h.engine.onForeground()

        val opens = h.engine.snapshot().events.filter { it.event.evt?.name == EventRules.APP_OPEN }
        assertEquals(2, opens.size)
        assertNotEquals(opens[0].event.sid, opens[1].event.sid)
        assertTrue(opens[1].event.evt?.props?.get("cold")?.jsonPrimitive?.boolean == false)
    }

    @Test
    fun queuedCountFollowsTheQueue() = runTest {
        val h = Harness(backgroundScope)
        h.engine.queuedCount.test {
            assertEquals(0, awaitItem())
            h.engine.screen("/")
            assertEquals(1, awaitItem())
            h.engine.flush(FlushTrigger.Manual)
            assertEquals(0, awaitItem())
        }
    }
}
