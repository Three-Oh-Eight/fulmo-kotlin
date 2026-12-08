package io.fulmo.analytics

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Event name, props and title caps, contract section 2.4 (`EventBuilder::evt()`'s caps). */
internal object EventRules {
    const val APP_OPEN = "app_open"

    private const val MAX_PROPS = 20
    private const val MAX_PROP_STRING = 1000
    private const val MAX_TITLE = 128
    private val NAME = Regex("^[A-Za-z0-9_.-]{1,255}$")
    private val PROP_KEY = Regex("^[A-Za-z0-9_.-]{1,100}$")

    /** Web category events (dropped by the backend) plus the SDK's own `app_open`. */
    private val RESERVED = setOf("outbound_click", "download_click", "scroll_depth", APP_OPEN)

    fun nameViolation(name: String): String? =
        when {
            !NAME.matches(name) -> "event name must match [A-Za-z0-9_.-]{1,255}"
            name in RESERVED -> "event name '$name' is reserved"
            else -> null
        }

    /** Valid props only: bad keys and unsupported values are skipped, the rest cut at 20. */
    fun props(props: Map<String, Any?>): JsonObject? {
        val kept =
            props.entries
                .asSequence()
                .filter { PROP_KEY.matches(it.key) }
                .mapNotNull { (key, value) -> propValue(value)?.let { key to it } }
                .take(MAX_PROPS)
                .toMap()
        return if (kept.isEmpty()) null else JsonObject(kept)
    }

    /** The title when it is 1 to 128 characters without control characters, otherwise null. */
    fun title(title: String): String? = title.takeIf {
        it.length in 1..MAX_TITLE && it.none(Char::isISOControl)
    }

    private fun propValue(value: Any?): JsonPrimitive? =
        when (value) {
            is String -> JsonPrimitive(value.take(MAX_PROP_STRING))
            is Boolean -> JsonPrimitive(value)
            is Double -> value.takeIf { it.isFinite() }?.let { JsonPrimitive(it) }
            is Float -> value.takeIf { it.isFinite() }?.let { JsonPrimitive(it.toDouble()) }
            is Int -> JsonPrimitive(value.toLong())
            is Long -> JsonPrimitive(value)
            is Short -> JsonPrimitive(value.toLong())
            is Byte -> JsonPrimitive(value.toLong())
            else -> null
        }
}
