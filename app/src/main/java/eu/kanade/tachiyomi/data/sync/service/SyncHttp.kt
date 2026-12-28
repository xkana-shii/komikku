package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.network.await
import komikun.sync.InvalidStagedBackupException
import komikun.sync.MAX_SYNC_WIRE_BYTES
import komikun.sync.SyncDiskWriteException
import komikun.sync.SyncLimitExceededException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import okio.buffer
import okio.sink
import okio.source
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * SY-specific file
 *
 * Ported from TachiyomiSY (jobobby04/TachiyomiSY#1707), adapted to this fork:
 *
 * - The merge `POST` is sent through [RetryingHttp.sendOnce] and never replayed here. A merge that
 *   the server applied but whose answer was lost cannot be told apart from one it did not apply, so
 *   a replay is a second merge of the same cursor; the next run retries it instead.
 * - The shared client keeps this fork's budgets (a `connect` timeout and one request timeout that
 *   the probe shortens per call) instead of upstream's fixed read/write split, and still follows
 *   redirects: an install whose host answers with one must keep working.
 */
private const val ERROR_PREVIEW_LENGTH = 200

/**
 * A fixed-size answer (an error, a capabilities probe) is read up to this. A sync payload is never
 * read into memory at all: it goes through [RetryingHttp.sendToFile] / [writeResponseBodyToFile]
 * with the [MAX_SYNC_WIRE_BYTES] cap instead.
 */
internal const val BODY_LIMIT_BYTES = 64L * 1024

/** Chunk size of the capped streaming loops below. */
private const val STREAM_CHUNK_BYTES = 64L * 1024

private const val SERVER_STATUS_ERRORS_FROM = 500
private const val SERVER_STATUS_ERRORS_TO = 599

private val RETRY_DELAYS = listOf(5.seconds, 20.seconds)

/**
 * The client every SyncYomi request of one run shares, so the dispatcher and the connection pool are
 * reused instead of a fresh client (and pool) being built per call.
 */
internal fun buildSyncClient(connectTimeout: Duration, requestTimeout: Duration): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(connectTimeout)
    .readTimeout(requestTimeout)
    .writeTimeout(requestTimeout)
    .build()

/**
 * One answer of [RetryingHttp]. A payload answer ([isSuccessful] on a file call) carries an empty
 * [body] and the streamed file in [bodyFile]; every other answer reads its body up to
 * [BODY_LIMIT_BYTES] into [body].
 */
internal class HttpAnswer(
    val code: Int,
    val headers: Headers,
    val body: ByteArray,
    // KUN -->
    /** The file a successful [RetryingHttp.sendToFile]/[sendOnceToFile] streamed into, else null. */
    val bodyFile: File? = null,
    // KUN <--
) {
    val isSuccessful: Boolean get() = code in 200..299

    val isServerError: Boolean get() = code in SERVER_STATUS_ERRORS_FROM..SERVER_STATUS_ERRORS_TO

    fun text(): String = body.decodeToString()

    fun preview(): String = text().take(ERROR_PREVIEW_LENGTH)
}

private fun Throwable.causedByOutOfMemory(): Boolean =
    generateSequence(this) { it.cause }.any { it is OutOfMemoryError }

/**
 * Whether [this] failure is a connectivity failure the same request may succeed after, rather than a
 * final one. A request that ran out of memory is not retried: the next attempt would only do it
 * again.
 */
// KUN -->
// A limit breach is not a connectivity failure either: the same payload would breach it again, so
// the retry layer must not replay the request (see SyncLimitExceededException). A corrupt or
// malformed remote payload is final the same way: the same bytes would fail to decode again, so
// neither the retry layer may replay the request nor a failed run treat it as retryable (see
// InvalidStagedBackupException). A failed local write is final too: the same bytes would fail to
// land on disk again (see SyncDiskWriteException).
private fun Throwable.causedByInvalidStagedBackup(): Boolean =
    generateSequence(this) { it.cause }.any { it is InvalidStagedBackupException }

internal fun Throwable.isTransientNetworkFailure(): Boolean {
    // A service may carry a connectivity failure wrapped in its own exception (Drive's download
    // path wraps its transport failures in a generic one); the failure in the chain — not the
    // outermost type — is what decides whether the same request may succeed after.
    val chain = generateSequence(this) { it.cause }
    if (chain.any { it is SyncLimitExceededException || it is SyncDiskWriteException }) return false
    if (causedByInvalidStagedBackup()) return false
    if (causedByOutOfMemory()) return false
    return chain.any { it is IOException }
}
// KUN <--

/**
 * Sends a request and retries the ones that may safely be sent twice: a transport failure and a 5xx
 * answer are retried on the fixed [delays], and the last answer (or failure) is returned.
 *
 * Only an idempotent request may use [send]. A request the server applies on receipt goes through
 * [sendOnce], which makes exactly one attempt.
 */
internal class RetryingHttp(
    private val client: OkHttpClient,
    private val delays: List<Duration> = RETRY_DELAYS,
    private val pause: suspend (Duration) -> Unit = { delay(it) },
) {
    suspend fun send(
        request: Request,
        callTimeout: Duration? = null,
        // KUN -->
        // The default is the sync wire cap, not unbounded: no caller may trust a success body with
        // the whole connection (see [sendToFile] for the streaming alternative).
        bodyLimit: Long = MAX_SYNC_WIRE_BYTES,
        // KUN <--
    ): HttpAnswer {
        var retries = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val attempt = try {
                Result.success(sendOnce(request, callTimeout, bodyLimit))
            } catch (e: IOException) {
                if (!e.isTransientNetworkFailure()) throw e
                Result.failure(e)
            }
            val retryable = attempt.isFailure || attempt.getOrThrow().isServerError
            if (!retryable || retries == delays.size) return attempt.getOrThrow()
            pause(delays[retries++])
        }
    }

    suspend fun sendOnce(
        request: Request,
        callTimeout: Duration? = null,
        // KUN -->
        bodyLimit: Long = MAX_SYNC_WIRE_BYTES,
        // KUN <--
    ): HttpAnswer {
        val call = client.newCall(request)
        callTimeout?.let { call.timeout().timeout(it.inWholeMilliseconds, TimeUnit.MILLISECONDS) }
        return call.await().use { response ->
            // Only a success payload is ever decoded from bytes, so only it is trusted with the body.
            val limit = if (response.isSuccessful) bodyLimit else BODY_LIMIT_BYTES
            // KUN -->
            // No uncapped read remains: even the default success cap is bounded, so the body is
            // always read through peekBody (a whole payload belongs in sendToFile, not in memory).
            val body = response.peekBody(limit).bytes()
            // KUN <--
            HttpAnswer(response.code, response.headers, body)
        }
    }

    // KUN -->
    /**
     * Sends [request] and streams a successful answer's body into [destination] under
     * [bodyLimitBytes], retrying only what [send] retries. Each attempt truncates [destination],
     * so a partial stream from a failed attempt never survives into the next one or into the
     * answer. A limit breach throws [SyncLimitExceededException] and is never retried.
     */
    suspend fun sendToFile(
        request: Request,
        destination: File,
        callTimeout: Duration? = null,
        bodyLimitBytes: Long = MAX_SYNC_WIRE_BYTES,
    ): HttpAnswer {
        var retries = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val attempt = try {
                Result.success(sendOnceToFile(request, destination, callTimeout, bodyLimitBytes))
            } catch (e: IOException) {
                // A failed attempt may have streamed a partial body: never leave it behind.
                destination.delete()
                if (!e.isTransientNetworkFailure()) throw e
                Result.failure(e)
            }
            val retryable = attempt.isFailure || attempt.getOrThrow().isServerError
            if (!retryable || retries == delays.size) return attempt.getOrThrow()
            pause(delays[retries++])
        }
    }

    /**
     * One attempt of [sendToFile]: exactly one request, streamed to [destination] on success under
     * [bodyLimitBytes]; a non-success answer reads only its capped error body, like [sendOnce].
     */
    suspend fun sendOnceToFile(
        request: Request,
        destination: File,
        callTimeout: Duration? = null,
        bodyLimitBytes: Long = MAX_SYNC_WIRE_BYTES,
        // KNS -->
        onDownload: (read: Long, total: Long) -> Unit = { _, _ -> },
        // KNS <--
    ): HttpAnswer {
        // Every attempt truncates the destination, as [sendToFile] promises: a non-success answer
        // never writes it, so a pre-existing or partial file would otherwise survive the run.
        destination.delete()
        val call = client.newCall(request)
        callTimeout?.let { call.timeout().timeout(it.inWholeMilliseconds, TimeUnit.MILLISECONDS) }
        return call.await().use { response ->
            if (response.isSuccessful) {
                try {
                    writeResponseBodyToFile(response, destination, bodyLimitBytes, /* KNS --> */ onDownload /* KNS <-- */)
                } catch (e: Throwable) {
                    // KUN -->
                    // A failed stream may have left a partial file behind: never leave it for the
                    // caller to trip over (a limit breach is not transient, so nothing retries).
                    // Throwable, not Exception: an OutOfMemoryError must not leave the partial file.
                    destination.delete()
                    throw e
                    // KUN <--
                }
                HttpAnswer(response.code, response.headers, ByteArray(0), destination)
            } else {
                HttpAnswer(response.code, response.headers, response.peekBody(BODY_LIMIT_BYTES).bytes())
            }
        }
    }
    // KUN <--
}

// KUN -->
/**
 * Streams a successful response's body into [destination] under [limitBytes]: the announced
 * `Content-Length` is prechecked, then every byte is counted as it is written, and a body that
 * passes the cap throws [SyncLimitExceededException] (a partial file may be left behind; the
 * caller deletes it). Returns the number of bytes written.
 */
internal fun writeResponseBodyToFile(
    response: Response,
    destination: File,
    limitBytes: Long = MAX_SYNC_WIRE_BYTES,
    // KNS -->
    onProgress: (read: Long, total: Long) -> Unit = { _, _ -> },
    // KNS <--
): Long {
    val body = response.body ?: throw IOException("Response carries no body")
    val announced = body.contentLength()
    if (announced != -1L && announced > limitBytes) {
        throw SyncLimitExceededException("Response body exceeds $limitBytes bytes")
    }
    var total = 0L
    destination.delete()
    // KUN -->
    // Everything writing the local destination is a disk operation, not a transport one: a
    // failure there (a full disk, a permission problem) must not classify as a transient
    // network failure, or the retry layer would replay the request (see
    // isTransientNetworkFailure). The reads stay as they are: a failure of body.source() is the
    // transport failure it is.
    val sink = try {
        destination.sink().buffer()
    } catch (e: Exception) {
        throw SyncDiskWriteException("Failed to open $destination for the sync response", e)
    }
    try {
        body.source().use { source ->
            val chunk = Buffer()
            while (true) {
                val read = source.read(chunk, STREAM_CHUNK_BYTES)
                if (read == -1L) break
                total += read
                if (total > limitBytes) {
                    throw SyncLimitExceededException("Response body exceeds $limitBytes bytes")
                }
                try {
                    sink.write(chunk, read)
                } catch (e: Exception) {
                    throw SyncDiskWriteException("Failed to write the sync response to $destination", e)
                }
                // KNS -->
                onProgress(total, announced)
                // KNS <--
            }
        }
    } catch (e: Throwable) {
        // The stream failed (a limit breach, a transport failure): close quietly and let the
        // original failure travel — it is the one that matters.
        runCatching { sink.close() }
        throw e
    }
    try {
        // The close flushes the buffered tail; a failure there is a disk failure too.
        sink.close()
    } catch (e: Exception) {
        throw SyncDiskWriteException("Failed to flush the sync response to $destination", e)
    }
    // KUN <--
    return total
}

/**
 * The [copyInputStreamToFile] counterpart for a plain [InputStream] (a Drive download): streams
 * into [destination] counting every byte, and one past [limitBytes] throws
 * [SyncLimitExceededException]. Returns the number of bytes written.
 */
internal fun copyInputStreamToFile(
    inputStream: InputStream,
    destination: File,
    limitBytes: Long = MAX_SYNC_WIRE_BYTES,
): Long {
    var total = 0L
    val chunk = ByteArray(STREAM_CHUNK_BYTES.toInt())
    destination.delete()
    // KUN -->
    // Same split as writeResponseBodyToFile: the input stream's reads are the transport
    // failures; everything writing the local destination is a disk failure that must not
    // classify as transient (see isTransientNetworkFailure).
    val output = try {
        destination.outputStream()
    } catch (e: Exception) {
        throw SyncDiskWriteException("Failed to open $destination for the sync stream", e)
    }
    try {
        while (true) {
            val read = inputStream.read(chunk)
            if (read == -1) break
            total += read
            if (total > limitBytes) {
                throw SyncLimitExceededException("Stream exceeds $limitBytes bytes")
            }
            try {
                output.write(chunk, 0, read)
            } catch (e: Exception) {
                throw SyncDiskWriteException("Failed to write the sync stream to $destination", e)
            }
        }
    } catch (e: Throwable) {
        // The stream failed (a limit breach, a transport failure): close quietly and let the
        // original failure travel.
        runCatching { output.close() }
        throw e
    }
    try {
        // The close flushes the buffered tail; a failure there is a disk failure too.
        output.close()
    } catch (e: Exception) {
        throw SyncDiskWriteException("Failed to flush the sync stream to $destination", e)
    }
    // KUN <--
    return total
}
// KUN <--
