package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.sync.service.FakeSyncServer.Companion.drop
import eu.kanade.tachiyomi.data.sync.service.FakeSyncServer.Companion.fail
import eu.kanade.tachiyomi.data.sync.service.FakeSyncServer.Companion.reply
import eu.kanade.tachiyomi.network.GET
import komikun.sync.InvalidStagedBackupException
import komikun.sync.SyncDiskWriteException
import komikun.sync.SyncLimitExceededException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * SY-specific file
 *
 * Ported from TachiyomiSY (jobobby04/TachiyomiSY#1707), adapted to this fork's client budget. What
 * each test catches is the defect it would pass against: a retry layer that replays a request it
 * must not, or that gives up on one it must not.
 */
class SyncHttpTest {

    private val request = GET("http://sync.example/api/sync/v2/capabilities")
    private val paused = mutableListOf<Duration>()

    private fun http(server: FakeSyncServer) = RetryingHttp(
        client = server.client,
        delays = listOf(5.seconds, 20.seconds),
        pause = { paused += it },
    )

    @Test
    fun `the client waits 30 seconds to connect and the request budget to read and write`() {
        val client = buildSyncClient(connectTimeout = 30.seconds, requestTimeout = 10.minutes)

        assertEquals(30_000, client.connectTimeoutMillis)
        assertEquals(600_000, client.readTimeoutMillis)
        assertEquals(600_000, client.writeTimeoutMillis)
        assertEquals(0, client.callTimeoutMillis)
    }

    @Test
    fun `a dropped connection is retried once and succeeds`() = runTest {
        val server = FakeSyncServer(drop(), reply(200, "ok"))

        val answer = http(server).send(request)

        assertEquals(200, answer.code)
        assertEquals("ok", answer.text())
        assertEquals(2, server.requests.size)
        assertEquals(listOf(5.seconds), paused)
    }

    @Test
    fun `a server error is retried with growing delays and the last answer is returned`() = runTest {
        val server = FakeSyncServer(reply(500), reply(502), reply(503, "down"))

        val answer = http(server).send(request)

        assertEquals(503, answer.code)
        assertEquals("down", answer.text())
        assertEquals(3, server.requests.size)
        assertEquals(listOf(5.seconds, 20.seconds), paused)
    }

    @Test
    fun `a request that keeps dropping fails after three attempts`() = runTest {
        val server = FakeSyncServer(drop(), drop(), drop())

        val failure = runCatching { http(server).send(request) }.exceptionOrNull()

        assertTrue(failure is IOException)
        assertEquals(3, server.requests.size)
        assertEquals(listOf(5.seconds, 20.seconds), paused)
    }

    @Test
    fun `a client error is not retried`() = runTest {
        val server = FakeSyncServer(reply(400, "bad"))

        val answer = http(server).send(request)

        assertEquals(400, answer.code)
        assertEquals(1, server.requests.size)
        assertTrue(paused.isEmpty())
    }

    @Test
    fun `a payload too large answer is not retried`() = runTest {
        val server = FakeSyncServer(reply(413))

        val answer = http(server).send(request)

        assertEquals(413, answer.code)
        assertEquals(1, server.requests.size)
    }

    @Test
    fun `cancelling during the delay stops the retries`() = runTest {
        val server = FakeSyncServer(drop(), reply(200))
        lateinit var job: Job
        val cancelling = RetryingHttp(server.client, listOf(5.seconds, 20.seconds)) { job.cancel() }

        job = launch { cancelling.send(request) }
        job.join()

        assertTrue(job.isCancelled)
        assertEquals(1, server.requests.size)
    }

    @Test
    fun `an out of memory failure is not retried`() = runTest {
        val server = FakeSyncServer(fail(OutOfMemoryError()), reply(200))

        val failure = runCatching { http(server).send(request) }.exceptionOrNull()

        assertTrue(failure is IOException)
        assertEquals(1, server.requests.size)
        assertTrue(paused.isEmpty())
    }

    @Test
    fun `the call is limited to the timeout it is sent with`() = runTest {
        val server = FakeSyncServer(reply(200))

        http(server).send(request, callTimeout = 2.minutes)

        assertEquals(listOf(2.minutes), server.callTimeouts)
    }

    @Test
    fun `a call sent without a timeout is not limited as a whole`() = runTest {
        val server = FakeSyncServer(reply(200))

        http(server).send(request)

        assertEquals(listOf(Duration.ZERO), server.callTimeouts)
    }

    @Test
    fun `sending once does not retry a server error`() = runTest {
        val server = FakeSyncServer(reply(500), reply(200))

        val answer = http(server).sendOnce(request)

        assertEquals(500, answer.code)
        assertEquals(1, server.requests.size)
        assertTrue(paused.isEmpty())
    }

    @Test
    fun `an error body is read up to the limit and a success body in full`() = runTest {
        val big = ByteArray(200_000) { 'x'.code.toByte() }
        val server = FakeSyncServer(reply(400, big), reply(200, big))

        val error = http(server).send(request)
        val success = http(server).send(request)

        assertEquals(BODY_LIMIT_BYTES.toInt(), error.body.size)
        assertEquals(200_000, success.body.size)
    }

    @Test
    fun `a capped success body is read up to its limit`() = runTest {
        val big = ByteArray(200_000) { 'x'.code.toByte() }
        val server = FakeSyncServer(reply(200, big))

        val capped = http(server).send(request, bodyLimit = BODY_LIMIT_BYTES)

        assertEquals(BODY_LIMIT_BYTES.toInt(), capped.body.size)
    }

    // KUN -->
    @Test
    fun `sendToFile streams a successful body into the file and answers with an empty body`() = runTest {
        val payload = "sync payload".toByteArray()
        val server = FakeSyncServer(reply(200, payload))
        val destination = File.createTempFile("sync-http", ".proto")

        val answer = http(server).sendToFile(request, destination)

        assertEquals(200, answer.code)
        assertEquals(0, answer.body.size)
        assertSame(destination, answer.bodyFile)
        assertEquals("sync payload", destination.readText())
        assertEquals(1, server.requests.size)
        assertTrue(paused.isEmpty())
    }

    @Test
    fun `sendOnceToFile streams a successful body once and never retries`() = runTest {
        val payload = ByteArray(1000) { 'y'.code.toByte() }
        val server = FakeSyncServer(reply(200, payload), reply(200, payload))
        val destination = File.createTempFile("sync-http", ".proto")

        val answer = http(server).sendOnceToFile(request, destination)

        assertEquals(200, answer.code)
        assertSame(destination, answer.bodyFile)
        assertEquals(payload.toList(), destination.readBytes().toList())
        assertEquals(1, server.requests.size)
        assertTrue(paused.isEmpty())
    }

    @Test
    fun `a body over the limit is rejected and never retried`() = runTest {
        // Two replies are queued: a retry layer that replayed the request would consume the second.
        val server = FakeSyncServer(reply(200, ByteArray(100)), reply(200, ByteArray(100)))
        val destination = File.createTempFile("sync-http", ".proto")

        val failure = runCatching {
            http(server).sendToFile(request, destination, bodyLimitBytes = 10)
        }.exceptionOrNull()

        assertTrue(failure is SyncLimitExceededException)
        assertEquals(1, server.requests.size)
        assertTrue(paused.isEmpty())
    }

    @Test
    fun `an announced content length over the limit is rejected before the body is read`() = runTest {
        val server = FakeSyncServer(reply(200, ByteArray(100)))
        val destination = File.createTempFile("sync-http", ".proto")

        val failure = runCatching {
            http(server).sendOnceToFile(request, destination, bodyLimitBytes = 10)
        }.exceptionOrNull()

        assertTrue(failure is SyncLimitExceededException)
        assertEquals(1, server.requests.size)
        assertFalse(destination.exists())
    }

    @Test
    fun `a single-attempt limit breach leaves no partial destination behind`() = runTest {
        // An unknown content length skips the precheck and forces the counted loop. The body is
        // larger than one chunk, so the first chunk is written before the breach: the single
        // attempt must remove the partial file instead of leaving it for the caller.
        val server = FakeSyncServer(
            { request ->
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("status 200")
                    .body(
                        object : ResponseBody() {
                            override fun contentType(): MediaType? = null
                            override fun contentLength(): Long = -1L
                            override fun source(): okio.BufferedSource = Buffer().write(ByteArray(100_000))
                            override fun close() = Unit
                        },
                    )
                    .build()
            },
        )
        val destination = File.createTempFile("sync-http", ".proto")

        val failure = runCatching {
            http(server).sendOnceToFile(request, destination, bodyLimitBytes = 70_000)
        }.exceptionOrNull()

        assertTrue(failure is SyncLimitExceededException)
        assertFalse(destination.exists())
        assertEquals(1, server.requests.size)
        assertTrue(paused.isEmpty())
    }

    @Test
    fun `a failed file attempt leaves no partial destination behind`() = runTest {
        val server = FakeSyncServer(drop(), drop(), drop())
        val destination = File.createTempFile("sync-http", ".proto")
        destination.writeText("stale junk")

        val failure = runCatching { http(server).sendToFile(request, destination) }.exceptionOrNull()

        assertTrue(failure is IOException)
        assertEquals(3, server.requests.size)
        assertFalse(destination.exists())
    }

    @Test
    fun `a retried file request truncates the destination before streaming again`() = runTest {
        val server = FakeSyncServer(drop(), reply(200, "ok"))
        val destination = File.createTempFile("sync-http", ".proto")
        destination.writeText("stale junk")

        val answer = http(server).sendToFile(request, destination)

        assertEquals(200, answer.code)
        assertEquals("ok", destination.readText())
        assertEquals(2, server.requests.size)
        assertEquals(listOf(5.seconds), paused)
    }

    @Test
    fun `an all-server-error file run deletes a pre-existing destination`() = runTest {
        // sendToFile promises every attempt truncates the destination, but a non-success answer
        // never writes it: without the per-attempt delete the pre-existing file would survive the
        // whole run, and a caller tripping over it would read stale bytes as an answer.
        val server = FakeSyncServer(reply(500), reply(502), reply(503))
        val destination = File.createTempFile("sync-http", ".proto")
        destination.writeText("stale junk")

        val answer = http(server).sendToFile(request, destination)

        assertEquals(503, answer.code)
        assertEquals(null, answer.bodyFile)
        assertFalse(destination.exists())
        assertEquals(3, server.requests.size)
        assertEquals(listOf(5.seconds, 20.seconds), paused)
    }

    @Test
    fun `sendToFile returns the capped error body without retrying a client error`() = runTest {
        val big = ByteArray(200_000) { 'x'.code.toByte() }
        val server = FakeSyncServer(reply(400, big), reply(200, "never"))
        val destination = File.createTempFile("sync-http", ".proto")

        val answer = http(server).sendToFile(request, destination)

        assertEquals(400, answer.code)
        assertEquals(BODY_LIMIT_BYTES.toInt(), answer.body.size)
        assertEquals(null, answer.bodyFile)
        assertEquals(1, server.requests.size)
        assertTrue(paused.isEmpty())
    }

    @Test
    fun `sendOnceToFile does not retry a server error and reads only the capped error body`() = runTest {
        val big = ByteArray(200_000) { 'x'.code.toByte() }
        val server = FakeSyncServer(reply(500, big), reply(200, "never"))
        val destination = File.createTempFile("sync-http", ".proto")

        val answer = http(server).sendOnceToFile(request, destination)

        assertEquals(500, answer.code)
        assertEquals(BODY_LIMIT_BYTES.toInt(), answer.body.size)
        assertEquals(null, answer.bodyFile)
        assertEquals(1, server.requests.size)
        assertTrue(paused.isEmpty())
    }

    @Test
    fun `a corrupt remote payload is final while a plain connectivity failure is transient`() {
        // A plain IOException is a connectivity failure: the same request may succeed after.
        assertTrue(IOException("connection reset").isTransientNetworkFailure())
        // A corrupt or malformed remote payload is not: the same bytes would fail to decode
        // again, so neither the retry layer may replay the request nor a failed run treat it
        // as retryable.
        assertFalse(InvalidStagedBackupException("Malformed backup").isTransientNetworkFailure())
        // Wrapped in another IOException, the corrupt payload is still the failure underneath.
        val wrapped = IOException("staging failed", InvalidStagedBackupException("Malformed backup"))
        assertFalse(wrapped.isTransientNetworkFailure())
    }

    @Test
    fun `a connectivity failure wrapped in a service's own exception stays transient`() {
        // Drive's download path carries its transport failure inside a generic exception: what
        // decides retryability is the failure in the chain, not the outermost type, or a wrapped
        // connectivity failure would read as final and keep the full-sync backoff marker set.
        assertTrue(
            Exception("Failed to download sync data: timeout", IOException("timeout"))
                .isTransientNetworkFailure(),
        )
        // A wrapper without a transport failure in its chain is final like any other.
        assertFalse(Exception("not signed in").isTransientNetworkFailure())
    }

    @Test
    fun `a failed local write of a sync payload is final however it travels`() {
        // A full disk or a permission problem is not a connectivity failure: the same attempt
        // would fail the same way again, so neither the retry layer may replay the request nor
        // a failed run clear the full-sync backoff marker for it.
        assertFalse(
            SyncDiskWriteException("No space left on device", IOException("ENOSPC"))
                .isTransientNetworkFailure(),
        )
        // Wrapped in a transport-shaped IOException, it is still the disk failure underneath.
        assertFalse(
            IOException("failed", SyncDiskWriteException("No space left on device"))
                .isTransientNetworkFailure(),
        )
    }

    @Test
    fun `sendToFile does not replay a request whose staged destination cannot be written`() = runTest {
        // Two replies are queued: a retry layer that replayed the request would consume the second.
        val server = FakeSyncServer(reply(200, "payload"), reply(200, "payload"))
        // A non-empty directory can be neither deleted nor opened as the destination file.
        val destination = File.createTempFile("sync-http", ".proto")
        destination.delete()
        destination.mkdirs()
        File(destination, "blocker").writeText("x")

        val failure = runCatching {
            http(server).sendToFile(request, destination)
        }.exceptionOrNull()

        assertTrue(failure is SyncDiskWriteException)
        assertEquals(1, server.requests.size)
        assertTrue(paused.isEmpty())
        destination.deleteRecursively()
    }

    @Test
    fun `copyInputStreamToFile classifies a failed local write as final`() {
        val destination = File.createTempFile("sync-http", ".proto")
        destination.delete()
        destination.mkdirs()
        File(destination, "blocker").writeText("x")

        val failure = runCatching {
            copyInputStreamToFile(ByteArrayInputStream(ByteArray(16)), destination)
        }.exceptionOrNull()

        assertTrue(failure is SyncDiskWriteException)
        destination.deleteRecursively()
    }
    // KUN <--
}
