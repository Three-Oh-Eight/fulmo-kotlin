package io.fulmo.analytics

import java.security.SecureRandom

/** Wall clock in Unix milliseconds; tests inject a fake. */
internal fun interface Clock {
    fun nowMillis(): Long
}

internal object WallClock : Clock {
    override fun nowMillis(): Long = System.currentTimeMillis()
}

/** Randomness for ids and jitter; tests inject a deterministic fake. */
internal interface RandomSource {
    fun nextBytes(size: Int): ByteArray

    /** A value in `[0, 1)`. */
    fun nextDouble(): Double
}

internal class SecureRandomSource(private val random: SecureRandom = SecureRandom()) :
    RandomSource {
    override fun nextBytes(size: Int): ByteArray = ByteArray(size).also(random::nextBytes)

    override fun nextDouble(): Double = random.nextDouble()
}

internal fun ByteArray.toHex(): String =
    joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

/** [byteCount] random bytes as lowercase hex. */
internal fun RandomSource.hex(byteCount: Int): String = nextBytes(byteCount).toHex()

/** A lowercase UUID v4 (version and variant bits set). */
internal fun RandomSource.uuidV4(): String {
    val bytes = nextBytes(16)
    bytes[6] = ((bytes[6].toInt() and 0x0f) or 0x40).toByte()
    bytes[8] = ((bytes[8].toInt() and 0x3f) or 0x80).toByte()
    val h = bytes.toHex()
    return "${h.substring(0, 8)}-${h.substring(8, 12)}-${h.substring(12, 16)}-" +
        "${h.substring(16, 20)}-${h.substring(20)}"
}

/**
 * Receives the SDK's diagnostics. Messages never contain an IP, User-Agent, `sid`, `tid` or token
 * (contract section 6.4).
 */
public interface FulmoLogger {
    public fun debug(message: String)

    public fun warn(message: String, error: Throwable? = null)
}
