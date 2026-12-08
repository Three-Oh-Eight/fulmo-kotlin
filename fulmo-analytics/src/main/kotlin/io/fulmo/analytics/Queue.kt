package io.fulmo.analytics

/**
 * Applies the age limit and the cap to unsealed events. A sealed batch keeps its events and its id
 * while it is retried, so an earlier accepted attempt is never counted twice; the backend rejects
 * expired events one by one. Only a sealed batch whose every event expired is dropped as a whole.
 */
internal fun QueueState.withinLimits(now: Long): QueueState {
    val cutoff = now - Limits.MAX_EVENT_AGE_MS
    val keptSealed = sealed?.takeUnless { batch -> batch.events.all { it.ts < cutoff } }
    val fresh = events.filter { it.event.ts >= cutoff }
    val room = Limits.QUEUE_CAP - (keptSealed?.events?.size ?: 0)
    val kept = if (fresh.size > room) fresh.takeLast(room) else fresh
    return if (keptSealed == sealed && kept.size == events.size) {
        this
    } else {
        copy(events = kept, sealed = keptSealed)
    }
}

/** Seals the oldest up to 50 events that share one consent claim, unless a batch is sealed. */
internal fun QueueState.sealNext(newId: () -> String): QueueState {
    if (sealed != null || events.isEmpty()) return this
    val claim = events.first().consent
    val batch =
        events.asSequence().take(Limits.BATCH_SIZE).takeWhile { it.consent == claim }.toList()
    return QueueState(
        events = events.drop(batch.size),
        sealed = SealedBatch(id = newId(), consent = claim, events = batch.map { it.event }),
    )
}
