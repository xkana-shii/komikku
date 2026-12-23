package eu.kanade.tachiyomi.data.sync.service

import android.content.Context
import android.util.Log
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.sync.SyncNotifier
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import komikun.sync.MAX_SYNC_ENTRY_BYTES
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

// KUN -->
/**
 * The WebDAV sync's overwrite blocker: a download that answers success but delivers a truncated
 * or malformed body must not be mistaken for "the remote has nothing to merge with" — that would
 * overwrite the remote with the local library and lose every remote change. The server here is a
 * real local socket, so the truncation travels through OkHttp's real stream semantics (a declared
 * `Content-Length` the body never reaches ends in an [IOException] mid-stream), not a canned
 * answer. A malformed but fully downloaded body keeps the established behaviour: it is invalid
 * content, so the run pushes the local library over it.
 */
class WebDavSyncServiceTest {

    private val prefs = SyncPreferences(InMemoryPreferenceStore())
    private val notifier = mockk<SyncNotifier>(relaxed = true)

    /**
     * The JVM's `android.util.Log` stub throws "not mocked"; the service logs through `xLog*`,
     * which falls back to `Log` when XLog is not initialized. Mocking the two calls the fallback
     * makes lets the real failure travel to the assertions below.
     */
    private fun mockAndroidLogFallback() {
        mockkStatic(Log::class)
        every { Log.getStackTraceString(any()) } returns ""
        every { Log.println(any(), any(), any()) } returns 0
    }

    private fun webDavService(port: Int): WebDavSyncService {
        prefs.webDavUrl.set("http://127.0.0.1:$port")
        // An empty folder skips the MKCOL round-trip that runs before doSync's failure handling.
        prefs.webDavFolder.set("")
        prefs.webDavUsername.set("user")
        prefs.webDavPassword.set("pass")
        return WebDavSyncService(mockk<Context>(relaxed = true), Json, prefs, notifier)
    }

    private fun localBackup(): Backup = Backup(
        backupManga = listOf(BackupManga(source = 42, url = "/manga/1", title = "Local manga")),
    )

    /** The WebDAV temp files of the system temp directory, for the cleanup assertions. */
    private fun webDavTempFiles(): Set<String> =
        File(System.getProperty("java.io.tmpdir"))
            .list { _, name -> name.startsWith("webdav-") }
            ?.toSortedSet()
            ?: emptySet()

    private fun startServer(handler: (HttpExchange) -> Unit): HttpServer {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/", handler)
        server.start()
        return server
    }

    /** Protobuf wire format: a base-128 varint, the encoding entry lengths use. */
    private fun varint(value: Long): ByteArray {
        val out = ByteArrayOutputStream()
        var remaining = value
        while (remaining and 0x7FL.inv() != 0L) {
            out.write((remaining and 0x7F).toInt() or 0x80)
            remaining = remaining ushr 7
        }
        out.write(remaining.toInt())
        return out.toByteArray()
    }
    // KUN <--

    @Test
    fun `a truncated download fails the sync instead of overwriting the remote`() = runBlocking {
        val puts = AtomicInteger(0)
        val server = startServer { exchange ->
            when (exchange.requestMethod) {
                "GET" -> {
                    // Announce more than the server sends: the client must see the stream end
                    // early rather than read a complete payload.
                    exchange.responseHeaders.add("ETag", "\"truncated-etag\"")
                    exchange.sendResponseHeaders(HttpURLConnection.HTTP_OK, 4096)
                    exchange.responseBody.write(ByteArray(64))
                    exchange.close()
                }
                "PUT" -> {
                    puts.incrementAndGet()
                    exchange.requestBody.readBytes()
                    exchange.sendResponseHeaders(HttpURLConnection.HTTP_OK, -1)
                    exchange.close()
                }
                else -> {
                    exchange.sendResponseHeaders(405, -1)
                    exchange.close()
                }
            }
        }
        val tempBefore = webDavTempFiles()
        mockAndroidLogFallback()
        try {
            val result = webDavService(server.address.port).doSync(
                SyncData(deviceId = "device", backup = localBackup()),
                full = true,
                itemsMode = false,
                knownFields = null,
            )

            // The run failed instead of treating the truncated payload as "remote has nothing" ...
            assertNull(result.backup)
            assertFalse(result.changed)
            assertFalse(result.localEcho)
            assertTrue(result.failure is IOException, "expected an IOException, got ${result.failure}")
            // ... and never reached the overwrite PUT that would clobber the remote.
            assertEquals(0, puts.get())
            // The failed pull left no temp file behind.
            assertEquals(tempBefore, webDavTempFiles())
        } finally {
            unmockkStatic(Log::class)
            server.stop(0)
        }
    }

    @Test
    fun `a malformed but fully downloaded body still overwrites the remote`() = runBlocking {
        val puts = AtomicInteger(0)
        // A complete answer whose first tag is an unsupported wire type: the staged decode fails
        // deterministically, with every byte delivered.
        val malformed = "this is not a protobuf backup".toByteArray()
        val server = startServer { exchange ->
            when (exchange.requestMethod) {
                "GET" -> {
                    exchange.responseHeaders.add("ETag", "\"malformed-etag\"")
                    exchange.sendResponseHeaders(HttpURLConnection.HTTP_OK, malformed.size.toLong())
                    exchange.responseBody.write(malformed)
                    exchange.close()
                }
                "PUT" -> {
                    puts.incrementAndGet()
                    exchange.requestBody.readBytes()
                    exchange.sendResponseHeaders(HttpURLConnection.HTTP_OK, -1)
                    exchange.close()
                }
                else -> {
                    exchange.sendResponseHeaders(405, -1)
                    exchange.close()
                }
            }
        }
        val tempBefore = webDavTempFiles()
        mockAndroidLogFallback()
        try {
            val result = webDavService(server.address.port).doSync(
                SyncData(deviceId = "device", backup = localBackup()),
                full = true,
                itemsMode = false,
                knownFields = null,
            )

            // The invalid content is the remote's to lose: the run pushes the local library and
            // echoes it, so the caller skips the restore.
            assertNull(result.backup)
            assertFalse(result.changed)
            assertTrue(result.localEcho)
            assertNull(result.failure)
            assertEquals(1, puts.get())
            // The returned payload is the caller's to close; afterwards no WebDAV temp survives.
            val staged = result.stagedBackup
            assertNotNull(staged)
            staged!!.close()
            assertEquals(tempBefore, webDavTempFiles())
        } finally {
            unmockkStatic(Log::class)
            server.stop(0)
        }
    }

    @Test
    fun `an oversized entry fails the sync instead of overwriting the remote`() = runBlocking {
        val puts = AtomicInteger(0)
        // A success body that opens one entry record (the Backup.backupManga tag 0x0A) and declares
        // a length past the per-entry cap: the reader rejects the declared length before any payload
        // is read, so the cap — not the content — fails the run. A cap breach must propagate, not be
        // mistaken for "invalid content" that the local library may overwrite.
        val oversized = byteArrayOf(0x0A) + varint(MAX_SYNC_ENTRY_BYTES + 1)
        val server = startServer { exchange ->
            when (exchange.requestMethod) {
                "GET" -> {
                    exchange.responseHeaders.add("ETag", "\"oversized-etag\"")
                    exchange.sendResponseHeaders(HttpURLConnection.HTTP_OK, oversized.size.toLong())
                    exchange.responseBody.write(oversized)
                    exchange.close()
                }
                "PUT" -> {
                    puts.incrementAndGet()
                    exchange.requestBody.readBytes()
                    exchange.sendResponseHeaders(HttpURLConnection.HTTP_OK, -1)
                    exchange.close()
                }
                else -> {
                    exchange.sendResponseHeaders(405, -1)
                    exchange.close()
                }
            }
        }
        val tempBefore = webDavTempFiles()
        mockAndroidLogFallback()
        try {
            val result = webDavService(server.address.port).doSync(
                SyncData(deviceId = "device", backup = localBackup()),
                full = true,
                itemsMode = false,
                knownFields = null,
            )

            // The cap breach failed the run instead of treating the payload as "remote has nothing" ...
            assertNull(result.backup)
            assertFalse(result.changed)
            assertFalse(result.localEcho)
            // ... with a limit failure (an IOException), never an overwrite.
            assertTrue(result.failure is IOException, "expected an IOException, got ${result.failure}")
            assertEquals(0, puts.get())
            // The failed pull left no temp file behind.
            assertEquals(tempBefore, webDavTempFiles())
        } finally {
            unmockkStatic(Log::class)
            server.stop(0)
        }
    }
}
