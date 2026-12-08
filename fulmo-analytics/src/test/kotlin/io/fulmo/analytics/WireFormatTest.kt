package io.fulmo.analytics

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Field names and shapes against the worked examples in contract section 9. */
class WireFormatTest {
    private val app =
        AppInfo(
            platform = "ios",
            name = "Dialed",
            version = "2.3.0",
            build = "412",
            os = "iOS 26.1",
            device = "mobile",
        )
    private val appOpen =
        WireEvt(EventRules.APP_OPEN, JsonObject(mapOf("cold" to JsonPrimitive(true))))

    @Test
    fun tier1BodyMatchesExample91() {
        val body =
            BatchBody(
                sentAt = 1_796_040_002_000,
                app = app,
                consent = ConsentClaim(a = 1),
                events =
                    listOf(
                        WireEvent(
                            EventType.EVENT,
                            1_796_039_990_000,
                            "/",
                            evt = appOpen,
                            sid = SID,
                            tid = TID,
                        ),
                        WireEvent(
                            EventType.PAGE_VIEW,
                            1_796_039_991_000,
                            "/rides/detail",
                            title = "Ride detail",
                            sid = SID,
                            tid = TID,
                        ),
                    ),
            )
        assertEquals(Json.parseToJsonElement(EXAMPLE_9_1), encode(body))
    }

    @Test
    fun tier0BodyMatchesExample92() {
        val body =
            BatchBody(
                sentAt = 1_796_040_002_000,
                app = app,
                events =
                    listOf(
                        WireEvent(EventType.EVENT, 1_796_039_990_000, "/", evt = appOpen),
                        WireEvent(
                            EventType.PAGE_VIEW,
                            1_796_039_991_000,
                            "/rides/detail",
                            title = "Ride detail",
                        ),
                    ),
            )
        val json = encode(body)
        assertEquals(Json.parseToJsonElement(EXAMPLE_9_2), json)
        assertFalse(json.containsKey("consent"))
        json["events"]?.jsonArray?.forEach {
            assertFalse(it.jsonObject.containsKey("sid"))
            assertFalse(it.jsonObject.containsKey("tid"))
        }
    }

    @Test
    fun userAgentAndAppObjectFollowTheAndroidFormat() {
        assertEquals(
            "Dialed/2.3.0 (Android 16; Phone)",
            AppMetadata.userAgent("Dialed", "2.3.0", "16", tablet = false),
        )
        assertEquals(
            "Dialed/2.3.0 (Android 16; Tablet)",
            AppMetadata.userAgent("Dialed", "2.3.0", "16", tablet = true),
        )
        assertEquals("16", AppMetadata.osVersion("16"))
        assertEquals("15.1", AppMetadata.osVersion("15.1 beta"))
        assertEquals("2.3.0beta", AppMetadata.cleanVersion("2.3.0 beta"))
        val info = AppMetadata.appInfo("Dialed", "2.3.0", "412", "16", tablet = true)
        assertEquals(
            AppInfo(
                name = "Dialed",
                version = "2.3.0",
                build = "412",
                os = "Android 16",
                device = "tablet",
            ),
            info,
        )
        assertEquals("android", info.platform)
    }

    private fun encode(body: BatchBody): JsonObject =
        Json.parseToJsonElement(WireJson.encodeToString(BatchBody.serializer(), body)).jsonObject

    private companion object {
        const val SID = "0b7e3c1a-5d2f-4e8a-9b6c-1f2e3d4c5b6a"
        const val TID = "a3f09c41d27e6b85"

        // Contract 9.1 without the optional lang and tz, which the backend does not forward.
        val EXAMPLE_9_1 =
            """
            {
              "sent_at": 1796040002000,
              "app": {"platform": "ios", "name": "Dialed", "version": "2.3.0", "build": "412", "os": "iOS 26.1", "device": "mobile"},
              "consent": {"v": 3, "a": 1, "sd": 0, "om": 0, "dl": 0, "utm": 0, "mk": 0, "rec": 0},
              "events": [
                {"type": "event", "ts": 1796039990000, "path": "/", "evt": {"name": "app_open", "props": {"cold": true}}, "sid": "0b7e3c1a-5d2f-4e8a-9b6c-1f2e3d4c5b6a", "tid": "a3f09c41d27e6b85"},
                {"type": "page_view", "ts": 1796039991000, "path": "/rides/detail", "title": "Ride detail", "sid": "0b7e3c1a-5d2f-4e8a-9b6c-1f2e3d4c5b6a", "tid": "a3f09c41d27e6b85"}
              ]
            }
            """
                .trimIndent()

        val EXAMPLE_9_2 =
            """
            {
              "sent_at": 1796040002000,
              "app": {"platform": "ios", "name": "Dialed", "version": "2.3.0", "build": "412", "os": "iOS 26.1", "device": "mobile"},
              "events": [
                {"type": "event", "ts": 1796039990000, "path": "/", "evt": {"name": "app_open", "props": {"cold": true}}},
                {"type": "page_view", "ts": 1796039991000, "path": "/rides/detail", "title": "Ride detail"}
              ]
            }
            """
                .trimIndent()
    }
}
