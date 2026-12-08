package io.fulmo.analytics

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal class HttpRequest(val url: String, val headers: Map<String, String>, val body: ByteArray)

internal sealed interface HttpResult {
    data class Response(val code: Int, val retryAfterSeconds: Long?, val body: String) : HttpResult

    data class Failure(val error: IOException) : HttpResult
}

/** Sends one request; tests inject a fake or point [OkHttpTransport] at MockWebServer. */
internal fun interface Transport {
    suspend fun send(request: HttpRequest): HttpResult
}

internal class OkHttpTransport(
    private val client: OkHttpClient,
    private val ioDispatcher: CoroutineDispatcher,
) : Transport {
    override suspend fun send(request: HttpRequest): HttpResult =
        withContext(ioDispatcher) {
            val builder = Request.Builder().url(request.url)
            request.headers.forEach { (name, value) -> builder.header(name, value) }
            val body = request.body.toRequestBody(JSON)
            try {
                client.newCall(builder.post(body).build()).execute().use { response ->
                    HttpResult.Response(
                        code = response.code,
                        retryAfterSeconds =
                            response.header("Retry-After")?.trim()?.toLongOrNull()?.takeIf {
                                it >= 0
                            },
                        body = response.body.string().take(MAX_BODY_CHARS),
                    )
                }
            } catch (e: IOException) {
                HttpResult.Failure(e)
            }
        }

    private companion object {
        val JSON = "application/json".toMediaType()
        const val MAX_BODY_CHARS = 8192
    }
}

internal fun gzip(bytes: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    GZIPOutputStream(out).use { it.write(bytes) }
    return out.toByteArray()
}
