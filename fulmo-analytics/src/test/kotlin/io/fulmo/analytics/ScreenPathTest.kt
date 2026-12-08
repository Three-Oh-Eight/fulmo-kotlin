package io.fulmo.analytics

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenPathTest {
    private val valid =
        listOf(
            "/",
            "/rides/detail",
            "/bikes/setup/edit",
            "/settings/account",
            "/onboarding/step-2",
            "/feedback",
            "/added",
            "/a/b/c/d/e/f/g/h",
            "/" + "s".repeat(48),
        )

    private val invalid =
        listOf(
            "",
            "rides",
            "/rides/8412",
            "/bikes/3f2a9c1e-aaaa/setup",
            "/settings/account?tab=email",
            "/users/jan@example.nl",
            "/search/enduro tyres",
            "/rides/",
            "//",
            "/Rides",
            "/rides.detail",
            "/rides#top",
            "/rides%20x",
            "/a/b/c/d/e/f/g/h/i",
            "/" + "s".repeat(49),
            "/deadbeef",
            "/abcdef12",
            "/rides/face-cafe",
            List(8) { "/" + "s".repeat(48) }.joinToString(""),
        )

    @Test
    fun validTemplatesPass() {
        valid.forEach { assertNull("expected valid: $it", ScreenPath.violation(it)) }
    }

    @Test
    fun invalidPathsAreRejected() {
        invalid.forEach { assertNotNull("expected invalid: $it", ScreenPath.violation(it)) }
    }

    @Test
    fun strictModeThrowsAndLenientModeDrops() = runTest {
        val strict = Harness(backgroundScope, strictPaths = true)
        val error = runCatching { strict.engine.screen("/rides/8412") }.exceptionOrNull()
        assertTrue(error is InvalidScreenPathException)

        val lenient = Harness(backgroundScope)
        lenient.engine.screen("/rides/8412")
        assertEquals(0, lenient.engine.snapshot().size)
        assertTrue(lenient.logger.lines.any { it.contains("invalid path") })
    }
}
