package io.fulmo.analytics

import java.io.File
import java.net.URI
import java.util.Base64
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Captures the exact requests the SDK sends, validates them against the canonical app ingest
 * schemas and pins them as wire fixtures, which laravel-fulmo replays against `POST /fulmo/app`.
 * Same scenarios and fixture format as fulmo-swift's `WireFixtureTests`.
 *
 * `FULMO_WRITE_FIXTURES=1` rewrites `src/test/resources/wire/`; without it the captured requests
 * must match the stored ones, ignoring `ts`, `sent_at`, ids and the batch id.
 */
class WireFixtureTest {
    @Test
    fun tierOneConsentAScreenAndACustomEvent() = runTest {
        val h = harness()
        h.engine.setConsent(true)
        h.clock.now += 1000
        h.engine.screen("/rides/detail", "Ride detail")
        h.clock.now += 1000
        h.engine.event("ride_saved", mapOf("count" to 2, "ok" to true))
        h.clock.now += 1000
        h.engine.flush(FlushTrigger.Manual)

        val request = h.recorded.requests.single()
        assertWire(request, identified = true, gzip = false)
        val types = events(request).map { it.jsonObject["type"]?.jsonPrimitive?.content }
        assertEquals(listOf("event", "page_view", "event"), types)
        assertTrue(request.json().containsKey("consent"))
        checkFixture(request, "tier1")
    }

    @Test
    fun tierZeroNoConsentAScreenAndACustomEvent() = runTest {
        val h = harness()
        h.engine.screen("/garage")
        h.clock.now += 1000
        h.engine.event("x")
        h.clock.now += 1000
        h.engine.flush(FlushTrigger.Manual)

        val request = h.recorded.requests.single()
        assertWire(request, identified = false, gzip = false)
        assertFalse(request.json().containsKey("consent"))
        // Tier 0 custom events are discarded by the backend, so the SDK never sends them.
        assertEquals(1, events(request).size)
        checkFixture(request, "tier0")
    }

    @Test
    fun aBatchOverOneKibIsGzipped() = runTest {
        val h = harness()
        h.engine.setConsent(true)
        SCREENS.forEach { (path, title) ->
            h.clock.now += 500
            h.engine.screen(path, title)
        }
        h.clock.now += 500
        h.engine.event("setup_shared", mapOf("fork" to "rear", "psi" to 62.5))
        h.clock.now += 1000
        h.engine.flush(FlushTrigger.Manual)

        val request = h.recorded.requests.single()
        assertWire(request, identified = true, gzip = true)
        assertEquals(SCREENS.size + 2, events(request).size)
        checkFixture(request, "gzip")
    }

    private fun TestScope.harness(): Harness = Harness(backgroundScope).apply { token = "token-a" }

    // --- wire assertions ---

    private fun assertWire(request: HttpRequest, identified: Boolean, gzip: Boolean) {
        assertEquals("/fulmo/app", URI(request.url).path)
        val headers = request.headers
        val expectedNames = buildSet {
            addAll(
                listOf("Content-Type", "Accept", "User-Agent", "X-Fulmo-Batch-Id", "Authorization"),
            )
            if (gzip) add("Content-Encoding")
        }
        assertEquals(expectedNames, headers.keys)
        assertEquals("application/json", headers["Content-Type"])
        assertEquals("application/json", headers["Accept"])
        assertEquals("Bearer token-a", headers["Authorization"])
        assertEquals(if (gzip) "gzip" else null, headers["Content-Encoding"])
        assertEquals("Dialed/2.3.0 (Android 16; Phone)", headers["User-Agent"])
        assertTrue(BATCH_ID_REGEX.matches(headers.getValue("X-Fulmo-Batch-Id")))
        assertEquals(emptyList<String>(), AppIngestSchemas.headerErrors(headers))

        val decoded = decodedBody(request)
        if (gzip) {
            assertArrayEquals(GZIP_MAGIC, request.body.copyOfRange(0, 3))
            assertTrue(decoded.size > Limits.GZIP_THRESHOLD_BYTES)
        }
        val text = decoded.decodeToString()
        assertTrue("sent_at integer ms", Regex("\"sent_at\":[0-9]{13}[,}]").containsMatchIn(text))
        assertEquals(emptyList<String>(), AppIngestSchemas.errors("batch", text))

        events(request).forEach { element ->
            val event = element.jsonObject
            assertTrue(Regex("^[0-9]{13}$").matches(event.getValue("ts").jsonPrimitive.content))
            if (identified) {
                assertTrue(BATCH_ID_REGEX.matches(event.getValue("sid").jsonPrimitive.content))
                assertTrue(TID_REGEX.matches(event.getValue("tid").jsonPrimitive.content))
            } else {
                assertNull(event["sid"])
                assertNull(event["tid"])
            }
        }
    }

    private fun events(request: HttpRequest): JsonArray =
        request.json().getValue("events").jsonArray

    private fun decodedBody(request: HttpRequest): ByteArray =
        if (request.headers["Content-Encoding"] == "gzip") gunzip(request.body) else request.body

    // --- fixtures ---

    private fun fixtureOf(request: HttpRequest, name: String): JsonObject {
        val gzip = request.headers["Content-Encoding"] == "gzip"
        return JsonObject(
            mapOf(
                "name" to JsonPrimitive(name),
                "method" to JsonPrimitive("POST"),
                "path" to JsonPrimitive(URI(request.url).path),
                "headers" to JsonObject(request.headers.mapValues { JsonPrimitive(it.value) }),
                "body_encoding" to JsonPrimitive(if (gzip) "base64" else "utf8"),
                "body" to
                    JsonPrimitive(
                        if (gzip) {
                            Base64.getEncoder().encodeToString(request.body)
                        } else {
                            request.body.decodeToString()
                        },
                    ),
                "sent_at" to JsonPrimitive(request.json().getValue("sent_at").jsonPrimitive.long),
            ),
        )
    }

    private fun checkFixture(request: HttpRequest, name: String) {
        val file = File(FIXTURE_DIR, "$name.json")
        val captured = fixtureOf(request, name)
        if (System.getenv("FULMO_WRITE_FIXTURES") == "1") {
            FIXTURE_DIR.mkdirs()
            file.writeText(pretty(captured, "") + "\n")
            return
        }
        assertTrue("missing fixture $file; run with FULMO_WRITE_FIXTURES=1", file.isFile)
        val stored = Json.parseToJsonElement(file.readText()).jsonObject
        assertEquals("$name drifted from its fixture", normalized(stored), normalized(captured))
    }

    /** The fixture with volatile values replaced and the body decoded, for comparison. */
    private fun normalized(fixture: JsonObject): JsonObject {
        val out = fixture.toMutableMap()
        out.remove("sent_at")
        fixture["headers"]?.jsonObject?.let { headers ->
            out["headers"] = JsonObject(headers + ("X-Fulmo-Batch-Id" to JsonPrimitive("<uuid>")))
        }
        val body = fixture["body"]?.jsonPrimitive?.content.orEmpty()
        val data =
            if (fixture["body_encoding"]?.jsonPrimitive?.content == "base64") {
                gunzip(Base64.getDecoder().decode(body))
            } else {
                body.encodeToByteArray()
            }
        val json = Json.parseToJsonElement(data.decodeToString()).jsonObject.toMutableMap()
        json["sent_at"] = JsonPrimitive("<ms>")
        json["events"]?.jsonArray?.let { events ->
            json["events"] =
                JsonArray(
                    events.map { element ->
                        val event = element.jsonObject.toMutableMap()
                        event["ts"] = JsonPrimitive("<ms>")
                        if (event.containsKey("sid")) event["sid"] = JsonPrimitive("<uuid>")
                        if (event.containsKey("tid")) event["tid"] = JsonPrimitive("<hex16>")
                        JsonObject(event)
                    },
                )
        }
        out["body"] = JsonObject(json)
        return JsonObject(out)
    }

    /** Foundation's `.prettyPrinted, .sortedKeys, .withoutEscapingSlashes` layout, as in Swift. */
    private fun pretty(element: JsonElement, indent: String): String =
        when (element) {
            is JsonObject ->
                if (element.isEmpty()) {
                    "{}"
                } else {
                    val inner = "$indent  "
                    element.entries
                        .sortedBy { it.key }
                        .joinToString(",\n", "{\n", "\n$indent}") { (key, value) ->
                            "$inner${JsonPrimitive(key)} : ${pretty(value, inner)}"
                        }
                }
            else -> element.toString()
        }

    private fun gunzip(bytes: ByteArray): ByteArray =
        GZIPInputStream(bytes.inputStream()).use { it.readBytes() }

    private companion object {
        val FIXTURE_DIR = File("src/test/resources/wire")
        val GZIP_MAGIC = byteArrayOf(0x1f, 0x8b.toByte(), 0x08)
        val SCREENS =
            listOf(
                "/rides" to "Rides",
                "/rides/detail" to "Ride detail",
                "/rides/map" to "Ride map",
                "/garage" to "Garage",
                "/bikes/setup" to "Bike setup",
                "/bikes/setup/edit" to "Edit setup",
                "/service" to "Service",
                "/service/new" to "New service",
                "/settings" to "Settings",
                "/settings/account" to "Account",
                "/onboarding/step-2" to "Onboarding",
            )
    }
}
