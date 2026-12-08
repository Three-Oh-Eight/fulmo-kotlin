package io.fulmo.analytics

import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

/** Optional settings for [FulmoAnalytics.configure]. */
public data class FulmoOptions(
    /** Dispatcher for disk and network work. */
    val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /**
     * Throw [InvalidScreenPathException] for a bad path; null means "when the app is debuggable".
     */
    val strictPathChecks: Boolean? = null,
    /** Base client (the SDK sets its own 30 s call timeout); null builds a fresh one. */
    val okHttpClient: OkHttpClient? = null,
    /** Diagnostics sink; null logs to Logcat under the tag `Fulmo`. */
    val logger: FulmoLogger? = null,
)

/**
 * Consent-aware app analytics for Fulmo, sent to the host app's own backend (`POST
 * {backend}/fulmo/app`, served by laravel-fulmo). See `docs/app-ingest.md` in Fulmo.
 *
 * Call [configure] once from `Application.onCreate`; every other call before it is ignored.
 */
public object FulmoAnalytics {
    private val lock = Any()
    @Volatile private var runtime: FulmoRuntime? = null

    /**
     * @param endpoint full URL of the backend route, e.g. `https://dialed.at/fulmo/app`
     * @param appName `^[A-Za-z0-9._-]{1,64}$`, sent as `app.name` and the User-Agent product
     * @param tokenProvider called before every attempt, the token is never stored; null pauses
     *   sending while the queue keeps filling
     * @param requiresToken false when the backend route needs no auth (a null token then sends)
     */
    public fun configure(
        context: Context,
        endpoint: String,
        appName: String,
        tokenProvider: suspend () -> String?,
        requiresToken: Boolean = true,
        options: FulmoOptions = FulmoOptions(),
    ) {
        require(AppMetadata.isValidName(appName)) { "appName must match ^[A-Za-z0-9._-]{1,64}$" }
        requireNotNull(endpoint.toHttpUrlOrNull()) { "endpoint must be an http(s) URL" }
        synchronized(lock) {
            if (runtime != null) return
            runtime =
                FulmoRuntime.create(
                    context.applicationContext,
                    endpoint,
                    appName,
                    tokenProvider,
                    requiresToken,
                    options,
                )
        }
    }

    /** Records a screen. [path] is a template such as `/rides/detail`, never an instance. */
    public fun screen(path: String, title: String? = null) {
        val rt = runtime ?: return
        if (!ScreenPath.check(path, rt.strictPaths, rt.logger)) return
        val ts = WallClock.nowMillis()
        rt.submit { screen(path, title, ts) }
    }

    /** Records a custom event. Only kept after analytics was granted (tier 1+). */
    public fun event(name: String, props: Map<String, Any> = emptyMap()) {
        val rt = runtime ?: return
        val ts = WallClock.nowMillis()
        rt.submit { event(name, props, ts) }
    }

    /** The user's in-app analytics choice. Withdrawal deletes `tid` and every identified event. */
    public fun setConsent(analytics: Boolean) {
        runtime?.submit { setConsent(analytics) }
    }

    /** Asks for delivery now; respects an active backoff or pause. */
    public fun flush() {
        runtime?.requestFlush(FlushTrigger.Manual)
    }

    internal suspend fun flushFromWorker() {
        runtime?.engine?.flushAfterInFlight(FlushTrigger.Background)
    }
}

/** Wires the engine to Android: storage, OkHttp, process lifecycle and WorkManager. */
internal class FulmoRuntime(
    val engine: FulmoEngine,
    val logger: FulmoLogger,
    val strictPaths: Boolean,
    private val scope: CoroutineScope,
    private val context: Context,
) : DefaultLifecycleObserver {
    private val commands = CommandLoop(scope, engine, logger)
    private var ticker: Job? = null

    fun submit(command: suspend FulmoEngine.() -> Unit) {
        commands.submit(command)
    }

    fun requestFlush(trigger: FlushTrigger) {
        val runtimeScope = scope
        submit { runtimeScope.launch { flush(trigger) } }
    }

    override fun onStart(owner: LifecycleOwner) {
        submit { onForeground() }
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                delay(Limits.FLUSH_INTERVAL_MS)
                engine.flush(FlushTrigger.Timer)
            }
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        ticker?.cancel()
        ticker = null
        submit { onBackground() }
        requestFlush(FlushTrigger.Background)
        FlushWorker.enqueue(context, logger)
    }

    companion object {
        fun create(
            context: Context,
            endpoint: String,
            appName: String,
            tokenProvider: suspend () -> String?,
            requiresToken: Boolean,
            options: FulmoOptions,
        ): FulmoRuntime {
            val logger = options.logger ?: LogcatLogger
            val handler = CoroutineExceptionHandler { _, e ->
                logger.warn("Fulmo: internal error", e)
            }
            val scope = CoroutineScope(SupervisorJob() + options.ioDispatcher + handler)
            val dir = File(context.noBackupFilesDir, "fulmo")
            val (app, userAgent) = AppMetadata.from(context, appName)
            val strict =
                options.strictPathChecks
                    ?: ((context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
            val client =
                (options.okHttpClient?.newBuilder() ?: OkHttpClient.Builder())
                    .callTimeout(Limits.REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .build()
            val engine =
                FulmoEngine(
                    config = EngineConfig(endpoint, app, userAgent, requiresToken, strict),
                    tokenProvider = tokenProvider,
                    queueStore =
                        FileQueueStore(File(dir, "queue.json"), options.ioDispatcher, logger),
                    installIdStore =
                        DataStoreInstallIdStore(File(dir, "install.preferences_pb"), scope),
                    transport = OkHttpTransport(client, options.ioDispatcher),
                    clock = WallClock,
                    random = SecureRandomSource(),
                    logger = logger,
                    scope = scope,
                )
            val runtime = FulmoRuntime(engine, logger, strict, scope, context)
            context.mainExecutor.execute {
                ProcessLifecycleOwner.get().lifecycle.addObserver(runtime)
            }
            return runtime
        }
    }
}

/**
 * Runs engine calls one at a time, in submission order. One consumer keeps calls in order; flushes
 * run beside it so recording never waits. A failing call (disk or DataStore error) is logged by
 * exception class and skipped, so later calls such as a consent withdrawal still run.
 */
internal class CommandLoop(
    scope: CoroutineScope,
    private val engine: FulmoEngine,
    private val logger: FulmoLogger,
) {
    private val commands = Channel<suspend FulmoEngine.() -> Unit>(Channel.UNLIMITED)

    init {
        scope.launch { for (command in commands) execute(command) }
    }

    fun submit(command: suspend FulmoEngine.() -> Unit) {
        commands.trySend(command)
    }

    // Any failure must not end the loop; the message is never logged as it may carry paths.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun execute(command: suspend FulmoEngine.() -> Unit) {
        try {
            engine.command()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Fulmo: command failed (${e::class.java.simpleName})")
        }
    }
}

private object LogcatLogger : FulmoLogger {
    private const val TAG = "Fulmo"

    override fun debug(message: String) {
        Log.d(TAG, message)
    }

    override fun warn(message: String, error: Throwable?) {
        Log.w(TAG, message, error)
    }
}
