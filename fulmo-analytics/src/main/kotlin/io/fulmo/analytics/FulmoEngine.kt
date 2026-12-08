package io.fulmo.analytics

import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal enum class FlushTrigger(val respectsBackoff: Boolean) {
    Timer(true),
    Threshold(true),
    Manual(true),
    Background(false),
    Retry(false),
}

internal enum class FlushResult {
    Drained,
    InFlight,
    Paused,
    BackingOff,
    NoToken,
    Unauthorized,
    Retrying,
}

internal data class EngineConfig(
    val endpoint: String,
    val app: AppInfo,
    val userAgent: String,
    val requiresToken: Boolean,
    val strictPaths: Boolean,
    val autoFlush: Boolean = true,
)

private enum class Choice {
    Unknown,
    Granted,
    Refused,
}

private data class Ids(val sid: String, val tid: String)

private sealed interface Sent {
    data class Done(val result: HttpResult) : Sent

    data object Unauthorized : Sent

    data object Superseded : Sent
}

private sealed interface Outcome {
    data object Delete : Outcome

    data class Drop(val reason: String) : Outcome

    data object Pause : Outcome

    data class Wait(val delayMs: Long) : Outcome
}

/**
 * The SDK core: consent state, identity, queue and delivery, per contract sections 6 to 8. Pure
 * Kotlin with every side effect injected, so it runs in JVM unit tests.
 *
 * The grant is persisted implicitly: a stored `tid` means analytics was granted. Withdrawal deletes
 * it, so after a restart a refused and an unknown choice both mean tier 0.
 */
@Suppress("LongParameterList")
internal class FulmoEngine(
    private val config: EngineConfig,
    private val tokenProvider: suspend () -> String?,
    private val queueStore: QueueStore,
    private val installIdStore: InstallIdStore,
    private val transport: Transport,
    private val clock: Clock,
    private val random: RandomSource,
    private val logger: FulmoLogger,
    private val scope: CoroutineScope,
) {
    private val stateMutex = Mutex()
    private val sendMutex = Mutex()

    // Guarded by stateMutex.
    private var state: QueueState? = null
    private var choice = Choice.Unknown
    private var tid: String? = null
    private var sid: String? = null
    private var sessionsStarted = 0
    private var backgroundedAt: Long? = null
    private var currentPath = "/"

    // Guarded by sendMutex.
    @Volatile private var attempt = 0
    @Volatile private var nextAttemptAt = 0L
    @Volatile private var pausedUntil = 0L
    private var retryJob: Job? = null

    private val queued = MutableStateFlow(0)

    /** Number of events on disk, sealed batch included. */
    val queuedCount: StateFlow<Int> = queued.asStateFlow()

    internal val backoffUntilMillis: Long
        get() = nextAttemptAt

    internal val pausedUntilMillis: Long
        get() = pausedUntil

    internal suspend fun snapshot(): QueueState = stateMutex.withLock { loadedState() }

    suspend fun screen(path: String, title: String? = null, ts: Long = clock.nowMillis()) {
        if (!ScreenPath.check(path, config.strictPaths, logger)) return
        val cleanTitle = title?.let { raw ->
            EventRules.title(raw).also {
                if (it == null) logger.warn("Fulmo: screen title dropped (1 to 128 characters)")
            }
        }
        stateMutex.withLock {
            loadedState()
            val ids = identityLocked(ts)
            currentPath = path
            appendLocked(
                WireEvent(
                    EventType.PAGE_VIEW,
                    ts,
                    path,
                    title = cleanTitle,
                    sid = ids?.sid,
                    tid = ids?.tid,
                ),
            )
        }
        afterAppend()
    }

    suspend fun event(
        name: String,
        props: Map<String, Any?> = emptyMap(),
        ts: Long = clock.nowMillis(),
    ) {
        val violation = EventRules.nameViolation(name)
        if (violation != null) {
            logger.warn("Fulmo: event dropped, $violation")
            return
        }
        val evt = WireEvt(name, EventRules.props(props))
        stateMutex.withLock {
            loadedState()
            val ids = identityLocked(ts)
            if (ids == null) {
                // Tier 0: the backend discards custom events, so they never leave the device.
                logger.debug("Fulmo: custom event not recorded without analytics consent")
                return
            }
            appendLocked(
                WireEvent(
                    EventType.EVENT,
                    ts,
                    currentPath,
                    evt = evt,
                    sid = ids.sid,
                    tid = ids.tid,
                ),
            )
        }
        afterAppend()
    }

    suspend fun setConsent(analytics: Boolean) {
        stateMutex.withLock {
            val current = loadedState()
            if (analytics) {
                if (choice == Choice.Granted && tid != null) return
                choice = Choice.Granted
                val install = newInstallIdLocked()
                sid = null
                startSessionLocked(clock.nowMillis(), install)
            } else {
                choice = Choice.Refused
                tid = null
                sid = null
                installIdStore.clear()
                val sealed = current.sealed?.takeUnless { b -> b.events.any { it.carriesIdentity } }
                saveLocked(
                    QueueState(
                        events = current.events.filterNot { it.event.carriesIdentity },
                        sealed = sealed,
                    ),
                )
            }
        }
        afterAppend()
    }

    suspend fun onForeground() {
        stateMutex.withLock {
            loadedState()
            val now = clock.nowMillis()
            val leftAt = backgroundedAt
            backgroundedAt = null
            if (leftAt != null && now - leftAt > Limits.SESSION_TIMEOUT_MS) sid = null
            if (choice == Choice.Granted && sid == null) {
                startSessionLocked(now, tid ?: newInstallIdLocked())
            }
        }
        afterAppend()
    }

    suspend fun onBackground() {
        stateMutex.withLock { backgroundedAt = clock.nowMillis() }
    }

    /** Sends sealed batches until the queue is empty or delivery has to wait. */
    suspend fun flush(trigger: FlushTrigger): FlushResult {
        if (!sendMutex.tryLock()) return FlushResult.InFlight
        try {
            return drainLocked(trigger)
        } finally {
            sendMutex.unlock()
        }
    }

    /** Waits for a running flush to end, then drains; used by the background worker. */
    suspend fun flushAfterInFlight(trigger: FlushTrigger): FlushResult = sendMutex.withLock {
        drainLocked(trigger)
    }

    private suspend fun drainLocked(trigger: FlushTrigger): FlushResult {
        while (true) {
            val now = clock.nowMillis()
            if (now < pausedUntil) return FlushResult.Paused
            if (trigger.respectsBackoff && now < nextAttemptAt) return FlushResult.BackingOff
            val batch = sealNextBatch(now) ?: return FlushResult.Drained
            val token = tokenProvider()
            if (config.requiresToken && token == null) return FlushResult.NoToken
            val result =
                when (val sent = sendWithReauth(batch, token)) {
                    // Keep the batch and back off like a transient failure; retrying the same
                    // rejected token on every flush would hammer the endpoint.
                    Sent.Unauthorized -> {
                        scheduleRetry(now, nextBackoffMs())
                        return FlushResult.Unauthorized
                    }
                    // Consent changed while the token was fetched: reseal from the current queue.
                    Sent.Superseded -> continue
                    is Sent.Done -> sent.result
                }
            handleResult(batch, result, now)?.let {
                return it
            }
        }
    }

    /** Applies the response to the queue; null means the batch is done and draining goes on. */
    private suspend fun handleResult(
        batch: SealedBatch,
        result: HttpResult,
        now: Long,
    ): FlushResult? =
        when (val outcome = outcomeOf(result)) {
            Outcome.Delete -> {
                logAccepted(batch, result)
                completeLocked(batch.id)
                null
            }
            is Outcome.Drop -> {
                logger.warn("Fulmo: batch ${batch.id} dropped (${outcome.reason})")
                completeLocked(batch.id)
                null
            }
            Outcome.Pause -> {
                logger.warn("Fulmo: app ingest is off on the backend, pausing for 1 hour")
                completeLocked(batch.id)
                pausedUntil = now + Limits.PAUSE_AFTER_404_MS
                FlushResult.Paused
            }
            is Outcome.Wait -> {
                scheduleRetry(now, outcome.delayMs)
                FlushResult.Retrying
            }
        }

    /**
     * Contract 8.3: on 401 or 403 ask the provider once more and retry once if the token changed. A
     * still rejected batch is [Sent.Unauthorized], which backs off and keeps the batch.
     */
    private suspend fun sendWithReauth(batch: SealedBatch, token: String?): Sent {
        if (!isStillSealed(batch)) return Sent.Superseded
        val first = send(batch, token)
        if (!first.isUnauthorized()) return Sent.Done(first)
        val renewed = tokenProvider()
        if (renewed == null || renewed == token) return Sent.Unauthorized
        if (!isStillSealed(batch)) return Sent.Superseded
        val second = send(batch, renewed)
        return if (second.isUnauthorized()) Sent.Unauthorized else Sent.Done(second)
    }

    /** False once a consent withdrawal (or expiry) removed [batch] while the token was fetched. */
    private suspend fun isStillSealed(batch: SealedBatch): Boolean = stateMutex.withLock {
        state?.sealed?.id == batch.id
    }

    private suspend fun send(batch: SealedBatch, token: String?): HttpResult {
        val body = BatchBody(clock.nowMillis(), config.app, batch.consent, batch.events)
        val json = WireJson.encodeToString(BatchBody.serializer(), body).encodeToByteArray()
        val compress = json.size > Limits.GZIP_THRESHOLD_BYTES
        val headers = buildMap {
            put("Content-Type", "application/json")
            put("Accept", "application/json")
            put("User-Agent", config.userAgent)
            put("X-Fulmo-Batch-Id", batch.id)
            if (compress) put("Content-Encoding", "gzip")
            if (token != null) put("Authorization", "Bearer $token")
        }
        return transport.send(
            HttpRequest(config.endpoint, headers, if (compress) gzip(json) else json),
        )
    }

    /** Contract 7.2. */
    private fun outcomeOf(result: HttpResult): Outcome =
        when (result) {
            is HttpResult.Failure -> Outcome.Wait(nextBackoffMs())
            is HttpResult.Response ->
                when (result.code) {
                    in 200..299 -> Outcome.Delete
                    HTTP_NOT_FOUND -> Outcome.Pause
                    HTTP_TOO_MANY_REQUESTS ->
                        Outcome.Wait(
                            result.retryAfterSeconds?.let(::retryAfterMs) ?: nextBackoffMs(),
                        )
                    in 400..499 -> Outcome.Drop(errorCode(result))
                    else -> Outcome.Wait(nextBackoffMs())
                }
        }

    /** Contract 8.4: full jitter, base 2 s, cap 5 minutes. */
    private fun nextBackoffMs(): Long {
        val ceiling =
            min(Limits.BACKOFF_CAP_MS, Limits.BACKOFF_BASE_MS shl attempt.coerceAtMost(MAX_SHIFT))
        attempt++
        return (random.nextDouble() * ceiling).toLong()
    }

    private fun retryAfterMs(seconds: Long): Long {
        val base = seconds * 1000
        return base + (random.nextDouble() * base * RETRY_AFTER_JITTER).toLong()
    }

    private suspend fun scheduleRetry(now: Long, delayMs: Long) {
        nextAttemptAt = now + delayMs
        if (!config.autoFlush) return
        val self = currentCoroutineContext()[Job]
        retryJob?.takeIf { it != self }?.cancel()
        retryJob = scope.launch {
            delay(delayMs)
            flush(FlushTrigger.Retry)
        }
    }

    private suspend fun completeLocked(batchId: String) {
        attempt = 0
        nextAttemptAt = 0
        stateMutex.withLock {
            val current = loadedState()
            if (current.sealed?.id == batchId) saveLocked(current.copy(sealed = null))
        }
    }

    private suspend fun sealNextBatch(now: Long): SealedBatch? = stateMutex.withLock {
        val current = loadedState()
        val next = current.withinLimits(now).sealNext { random.uuidV4() }
        if (next != current) saveLocked(next)
        next.sealed
    }

    private fun logAccepted(batch: SealedBatch, result: HttpResult) {
        val body = (result as? HttpResult.Response)?.body ?: return
        val counts =
            try {
                WireJson.decodeFromString(AcceptedBody.serializer(), body)
            } catch (e: IllegalArgumentException) {
                logger.debug("Fulmo: batch ${batch.id} accepted, counts unreadable (${e.message})")
                return
            }
        if (counts.rejectedCount > 0) {
            logger.warn(
                "Fulmo: batch ${batch.id} accepted=${counts.accepted} " +
                    "discarded=${counts.discarded} rejected=${counts.rejectedCount}",
            )
        }
    }

    private fun errorCode(result: HttpResult.Response): String {
        val code =
            try {
                WireJson.decodeFromString(ErrorBody.serializer(), result.body).error
            } catch (e: IllegalArgumentException) {
                logger.debug("Fulmo: error body unreadable (${e.message})")
                null
            }
        return code?.let { "${result.code} $it" } ?: "${result.code}"
    }

    private fun afterAppend() {
        if (config.autoFlush && queued.value >= Limits.FLUSH_THRESHOLD) {
            scope.launch { flush(FlushTrigger.Threshold) }
        }
    }

    // --- state helpers, all called with stateMutex held ---

    private suspend fun loadedState(): QueueState {
        state?.let {
            return it
        }
        val stored = installIdStore.read()
        tid = stored
        if (stored != null) choice = Choice.Granted
        val loaded = queueStore.load()
        state = loaded
        queued.value = loaded.size
        return loaded
    }

    private suspend fun saveLocked(next: QueueState) {
        state = next
        queueStore.save(next)
        queued.value = next.size
    }

    private suspend fun appendLocked(event: WireEvent) {
        val current = loadedState()
        val next =
            current
                .copy(events = current.events + QueuedEvent(event, claim()))
                .withinLimits(clock.nowMillis())
        saveLocked(next)
    }

    private fun claim(): ConsentClaim? =
        when (choice) {
            Choice.Granted -> ConsentClaim(a = 1)
            Choice.Refused -> ConsentClaim(a = 0)
            Choice.Unknown -> null
        }

    private suspend fun identityLocked(ts: Long): Ids? {
        if (choice != Choice.Granted) return null
        val install = tid ?: newInstallIdLocked()
        val session = sid ?: startSessionLocked(ts, install)
        return Ids(session, install)
    }

    private suspend fun newInstallIdLocked(): String {
        val install = random.hex(Limits.INSTALL_ID_BYTES)
        installIdStore.write(install)
        tid = install
        return install
    }

    /** A new `sid`, announced with `app_open` (contract 6.3). */
    private suspend fun startSessionLocked(ts: Long, install: String): String {
        val session = random.uuidV4()
        val cold = sessionsStarted == 0
        sessionsStarted++
        sid = session
        val evt = WireEvt(EventRules.APP_OPEN, JsonObject(mapOf("cold" to JsonPrimitive(cold))))
        appendLocked(WireEvent(EventType.EVENT, ts, "/", evt = evt, sid = session, tid = install))
        return session
    }

    private fun HttpResult.isUnauthorized(): Boolean =
        this is HttpResult.Response && (code == HTTP_UNAUTHORIZED || code == HTTP_FORBIDDEN)

    private companion object {
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_FORBIDDEN = 403
        const val HTTP_NOT_FOUND = 404
        const val HTTP_TOO_MANY_REQUESTS = 429
        const val MAX_SHIFT = 20
        const val RETRY_AFTER_JITTER = 0.1
    }
}
