package io.fulmo.analytics

/** Thrown in debug builds (or with `strictPathChecks = true`) for a path that breaks section 4. */
public class InvalidScreenPathException(path: String, reason: String) :
    IllegalArgumentException("Invalid Fulmo screen path '$path': $reason")

/** Screen path rules, contract section 4. The backend rejects the same paths. */
internal object ScreenPath {
    private const val MAX_LENGTH = 256
    private val WHOLE = Regex("^/$|^(/[a-z][a-z0-9_-]{0,47}){1,8}$")
    private val IDENTIFIER = Regex("^[a-f0-9_-]{8,}$")

    /** Returns why [path] is invalid, or null when it is a valid screen template. */
    fun violation(path: String): String? =
        when {
            path.length > MAX_LENGTH -> "longer than $MAX_LENGTH characters"
            !WHOLE.matches(path) ->
                "must be / or 1 to 8 lowercase segments, each starting with a letter"
            path.split('/').drop(1).any { IDENTIFIER.matches(it) } ->
                "a segment looks like an identifier (hex, UUID or hash)"
            else -> null
        }

    /** True when [path] may be queued; throws when [strict], otherwise logs and returns false. */
    fun check(path: String, strict: Boolean, logger: FulmoLogger): Boolean {
        val violation = violation(path) ?: return true
        if (strict) throw InvalidScreenPathException(path, violation)
        // The rejected path may hold user data, so only the rule it broke is logged.
        logger.warn("Fulmo: screen dropped, invalid path: $violation")
        return false
    }
}
