package io.fulmo.analytics

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** JSON settings for the wire body and the on-disk queue: nulls are left out, never sent. */
internal val WireJson = Json {
    explicitNulls = false
    encodeDefaults = true
    ignoreUnknownKeys = true
}

internal object EventType {
    const val PAGE_VIEW = "page_view"
    const val EVENT = "event"
}

/** `app` object, contract section 2.2. */
@Serializable
internal data class AppInfo(
    val platform: String = "android",
    val name: String,
    val version: String,
    val build: String,
    val os: String,
    val device: String,
)

/** `consent` claim, contract section 2.3. Apps only ever claim `a`; every other key is 0. */
@Serializable
internal data class ConsentClaim(
    val v: Int = POLICY_VERSION,
    val a: Int,
    val sd: Int = 0,
    val om: Int = 0,
    val dl: Int = 0,
    val utm: Int = 0,
    val mk: Int = 0,
    val rec: Int = 0,
) {
    companion object {
        const val POLICY_VERSION = 3
    }
}

@Serializable internal data class WireEvt(val name: String, val props: JsonObject? = null)

/** One event, contract section 2.4. `sid` and `tid` are present only at tier 1+. */
@Serializable
internal data class WireEvent(
    val type: String,
    val ts: Long,
    val path: String,
    val title: String? = null,
    val evt: WireEvt? = null,
    val sid: String? = null,
    val tid: String? = null,
) {
    val carriesIdentity: Boolean
        get() = sid != null || tid != null
}

/** The request body, contract section 2.1. */
@Serializable
internal data class BatchBody(
    @SerialName("sent_at") val sentAt: Long,
    val app: AppInfo,
    val consent: ConsentClaim? = null,
    val events: List<WireEvent>,
)

/** A queued event with the consent claim it was recorded under. */
@Serializable
internal data class QueuedEvent(val event: WireEvent, val consent: ConsentClaim? = null)

/** A sealed batch: id and content stay fixed across retries; only `sent_at` changes. */
@Serializable
internal data class SealedBatch(
    val id: String,
    val consent: ConsentClaim? = null,
    val events: List<WireEvent>,
)

/** Everything the SDK keeps on disk. */
@Serializable
internal data class QueueState(
    val events: List<QueuedEvent> = emptyList(),
    val sealed: SealedBatch? = null,
) {
    val size: Int
        get() = events.size + (sealed?.events?.size ?: 0)
}

@Serializable
internal data class AcceptedBody(
    val accepted: Int = 0,
    val discarded: Int = 0,
    @SerialName("rejected_count") val rejectedCount: Int = 0,
)

@Serializable internal data class ErrorBody(val error: String? = null)
