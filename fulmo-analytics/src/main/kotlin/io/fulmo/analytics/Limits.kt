package io.fulmo.analytics

/** Numbers from contract sections 6.3, 7 and 8. */
internal object Limits {
    const val QUEUE_CAP = 500
    const val MAX_EVENT_AGE_MS = 55 * 60 * 1000L
    const val BATCH_SIZE = 50
    const val FLUSH_THRESHOLD = 20
    const val FLUSH_INTERVAL_MS = 30_000L
    const val GZIP_THRESHOLD_BYTES = 1024
    const val SESSION_TIMEOUT_MS = 30 * 60 * 1000L
    const val PAUSE_AFTER_404_MS = 60 * 60 * 1000L
    const val BACKOFF_BASE_MS = 2_000L
    const val BACKOFF_CAP_MS = 5 * 60 * 1000L
    const val REQUEST_TIMEOUT_SECONDS = 30L
    const val INSTALL_ID_BYTES = 8
}
