package io.fulmo.analytics

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// runCurrent, not advanceUntilIdle: the loop lives in backgroundScope, which the latter skips.
@OptIn(ExperimentalCoroutinesApi::class)
class CommandLoopTest {
    @Test
    fun aFailingCommandDoesNotStopLaterOnes() = runTest {
        val h = Harness(backgroundScope)
        val loop = CommandLoop(backgroundScope, h.engine, h.logger)
        h.engine.setConsent(true)
        h.queueStore.failingSaves = 1

        loop.submit { screen("/rides") }
        loop.submit { setConsent(false) }
        loop.submit { screen("/settings") }
        runCurrent()

        assertTrue(h.logger.lines.contains("Fulmo: command failed (IOException)"))
        assertNull(h.installIds.tid)
        val events = h.queueStore.saved.events
        assertTrue(events.none { it.event.carriesIdentity })
        assertEquals("/settings", events.last().event.path)
    }
}
