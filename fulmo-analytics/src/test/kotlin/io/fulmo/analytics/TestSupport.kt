package io.fulmo.analytics

import java.io.IOException
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

internal val BATCH_ID_REGEX =
    Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")
internal val TID_REGEX = Regex("^[0-9a-f]{16}$")
internal const val MINUTE_MS = 60_000L

internal class FakeClock(var now: Long = 1_796_040_000_000L) : Clock {
    override fun nowMillis(): Long = now
}

internal class FakeRandom(seed: Long = 42) : RandomSource {
    private val random = java.util.Random(seed)
    var fraction = 0.5

    override fun nextBytes(size: Int): ByteArray = ByteArray(size).also(random::nextBytes)

    override fun nextDouble(): Double = fraction
}

internal class MemoryQueueStore : QueueStore {
    var saved = QueueState()

    /** The next this many saves throw, as a full disk would. */
    var failingSaves = 0

    override suspend fun load(): QueueState = saved

    override suspend fun save(state: QueueState) {
        if (failingSaves > 0) {
            failingSaves--
            throw IOException("disk full")
        }
        saved = state
    }
}

internal class MemoryInstallIdStore : InstallIdStore {
    var tid: String? = null

    override suspend fun read(): String? = tid

    override suspend fun write(tid: String) {
        this.tid = tid
    }

    override suspend fun clear() {
        tid = null
    }
}

internal class RecordingLogger : FulmoLogger {
    val lines = mutableListOf<String>()

    override fun debug(message: String) {
        lines += message
    }

    override fun warn(message: String, error: Throwable?) {
        lines += message
    }
}

internal class RecordingTransport : Transport {
    val requests = mutableListOf<HttpRequest>()
    val responses = ArrayDeque<HttpResult>()

    override suspend fun send(request: HttpRequest): HttpResult {
        requests += request
        return responses.removeFirstOrNull() ?: HttpResult.Response(202, null, "{}")
    }
}

internal fun HttpRequest.json(): JsonObject {
    val raw =
        if (headers["Content-Encoding"] == "gzip") {
            GZIPInputStream(body.inputStream()).use { it.readBytes() }
        } else {
            body
        }
    return Json.parseToJsonElement(raw.decodeToString()).jsonObject
}

internal class Harness(
    scope: CoroutineScope,
    val transport: Transport = RecordingTransport(),
    endpoint: String = ENDPOINT,
    requiresToken: Boolean = true,
    strictPaths: Boolean = false,
) {
    val clock = FakeClock()
    val random = FakeRandom()
    val queueStore = MemoryQueueStore()
    val installIds = MemoryInstallIdStore()
    val logger = RecordingLogger()
    var token: String? = "token-1"
    val tokenQueue = ArrayDeque<String?>()

    /** Runs inside the token provider with the 1-based call number, before the token returns. */
    var onTokenRequest: suspend (call: Int) -> Unit = {}
    private var tokenCalls = 0

    val engine =
        FulmoEngine(
            config =
                EngineConfig(
                    endpoint,
                    APP,
                    USER_AGENT,
                    requiresToken,
                    strictPaths,
                    autoFlush = false,
                ),
            tokenProvider = {
                onTokenRequest(++tokenCalls)
                if (tokenQueue.isEmpty()) token else tokenQueue.removeFirst()
            },
            queueStore = queueStore,
            installIdStore = installIds,
            transport = transport,
            clock = clock,
            random = random,
            logger = logger,
            scope = scope,
        )

    val recorded: RecordingTransport
        get() = transport as RecordingTransport

    companion object {
        const val ENDPOINT = "https://backend.example/fulmo/app"
        const val USER_AGENT = "Dialed/2.3.0 (Android 16; Phone)"
        val APP =
            AppInfo(
                name = "Dialed",
                version = "2.3.0",
                build = "412",
                os = "Android 16",
                device = "mobile",
            )
    }
}
