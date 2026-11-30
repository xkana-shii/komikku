package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.sync.chapterTombstoneKey
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.protobuf.ProtoBuf
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.util.UUID
import java.util.concurrent.TimeUnit

// KNS -->
/**
 * Opt-in wire test against a disposable official SyncYomi v1.7.4 server. Run it through
 * scripts/test-syncyomi-v174.ps1, which starts the pinned server on loopback. The test refuses a
 * server that has already been onboarded, creates its own API key through an admin web session,
 * and never prints credentials.
 *
 * v1.7.4 understands `deletedChapters` but not the later `items`/`applied` protocol. The deletion
 * assertion deliberately checks the client's legacy chapter-only acknowledgement behavior.
 */
@EnabledIfEnvironmentVariable(named = "SYNCYOMI_OFFICIAL_TEST_URL", matches = "http://127\\.0\\.0\\.1:[0-9]+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SyncYomiOfficialServerIntegrationTest {
    private val host = System.getenv("SYNCYOMI_OFFICIAL_TEST_URL")?.trimEnd('/')
        ?: error("SYNCYOMI_OFFICIAL_TEST_URL is required")
    private val client = OkHttpClient.Builder().callTimeout(60, TimeUnit.SECONDS).build()
    private val json = Json { ignoreUnknownKeys = true }
    private val protoBuf = ProtoBuf
    private val runId = UUID.randomUUID().toString()
    private val source = 7L
    private val mangaUrl = "/kns-sync-test/$runId/manga"
    private val chapterUrl = "$mangaUrl/chapter-1"
    private lateinit var apiKey: String

    @BeforeAll
    fun provisionDisposableAccount() {
        val onboardStatus = request("/api/auth/onboard", "GET") { it.code }
        assertEquals(204, onboardStatus, "The integration test requires a new disposable server")

        val credentials = """{"username":"kns-$runId","password":"${UUID.randomUUID()}"}"""
        assertEquals(204, postJson("/api/auth/onboard", credentials) { it.code })

        val cookie = postJson("/api/auth/login", credentials) { response ->
            assertEquals(204, response.code)
            response.header("Set-Cookie")?.substringBefore(';')
        }
        assertNotNull(cookie, "SyncYomi did not create an admin session")

        apiKey = postJson("/api/keys", """{"name":"kns-$runId","scopes":[]}""", cookie) { response ->
            assertEquals(201, response.code)
            json.parseToJsonElement(response.body.string()).jsonObject.getValue("key").jsonPrimitive.content
        }
        assertTrue(apiKey.isNotBlank())
    }

    @Test
    fun `two devices merge delta full snapshot and chapter deletion on official server`() {
        val a = Device("a")
        val b = Device("b")
        val firstModified = System.currentTimeMillis() / 1000 - 30
        val initial = Backup(
            backupManga = listOf(
                manga(version = 1, modifiedAt = firstModified, read = false),
            ),
        )

        a.merge(initial, full = true)
        val firstFull = b.merge(Backup(), full = true)
        assertEquals(1, firstFull.backupManga.single { it.url == mangaUrl }.chapters.size)
        assertFalse(firstFull.backupManga.single { it.url == mangaUrl }.chapters.single().read)

        b.merge(
            Backup(backupManga = listOf(manga(version = 2, modifiedAt = firstModified + 1, read = true))),
            full = false,
        )
        val delta = a.merge(Backup(), full = false)
        assertTrue(delta.backupManga.single { it.url == mangaUrl }.chapters.single().read)
        val secondFull = a.merge(Backup(), full = true)
        assertTrue(secondFull.backupManga.single { it.url == mangaUrl }.chapters.single().read)

        val chapterKey = chapterTombstoneKey(source, mangaUrl, chapterUrl)
        val body = json.encodeToString(
            DeletionRequest.serializer(),
            DeletionRequest(
                items = listOf(DeletionItem("chapter", chapterKey)),
                deletedChapters = listOf(chapterKey),
            ),
        )
        val acknowledgement = a.delete(body)
        val acknowledgedCount = json.parseToJsonElement(acknowledgement)
            .jsonObject.getValue("acknowledged").jsonPrimitive.content.toInt()
        assertEquals(1, acknowledgedCount)
        val clientAcknowledgement = acknowledgedDeletions(
            acknowledgement,
            chapters = listOf(chapterKey),
            mangas = listOf("$source|$mangaUrl"),
            histories = listOf(chapterKey),
        )
        assertEquals(setOf(chapterKey), clientAcknowledgement.chapters.toSet())
        assertTrue(clientAcknowledgement.mangas.isEmpty())
        assertTrue(clientAcknowledgement.histories.isEmpty())
        assertTrue(a.snapshot().backupManga.single { it.url == mangaUrl }.chapters.none { it.url == chapterUrl })
    }

    private fun manga(version: Long, modifiedAt: Long, read: Boolean) = BackupManga(
        source = source,
        url = mangaUrl,
        title = "KNS integration fixture",
        favorite = true,
        version = version,
        lastModifiedAt = modifiedAt,
        chapters = listOf(
            BackupChapter(
                url = chapterUrl,
                name = "Chapter 1",
                read = read,
                version = version,
                lastModifiedAt = modifiedAt,
            ),
        ),
    )

    private inner class Device(name: String) {
        private val id = "kns-$runId-$name"
        private var cursor = 0L

        fun merge(backup: Backup, full: Boolean): Backup {
            val request = Request.Builder()
                .url("$host/api/sync/v2/merge")
                .header("X-API-Token", apiKey)
                .header("X-Device-ID", id)
                .header("X-Device-Name", "KNS integration test")
                .header("X-Sync-Cursor", cursor.toString())
                .header("X-Sync-Full", full.toString())
                .header("Content-Encoding", "gzip")
                .post(BackupRequestBody(backup, protoBuf, gzip = true))
                .build()
            return client.newCall(request).execute().use { response ->
                assertEquals(200, response.code, "SyncYomi merge failed")
                cursor = response.header("X-Sync-Cursor")?.toLongOrNull()
                    ?: error("SyncYomi omitted the cursor")
                protoBuf.decodeFromByteArray(Backup.serializer(), response.body.bytes())
            }
        }

        fun snapshot(): Backup {
            val request = Request.Builder()
                .url("$host/api/sync/v2/snapshot")
                .header("X-API-Token", apiKey)
                .header("X-Device-ID", id)
                .header("X-Device-Name", "KNS integration test")
                .get()
                .build()
            return client.newCall(request).execute().use { response ->
                assertEquals(200, response.code, "SyncYomi snapshot failed")
                protoBuf.decodeFromByteArray(Backup.serializer(), response.body.bytes())
            }
        }

        fun delete(body: String): String {
            val request = Request.Builder()
                .url("$host/api/sync/v2/deletions")
                .header("X-API-Token", apiKey)
                .header("X-Device-ID", id)
                .header("X-Device-Name", "KNS integration test")
                .post(body.toRequestBody("application/json".toMediaType()))
                .build()
            return client.newCall(request).execute().use { response ->
                assertEquals(200, response.code, "SyncYomi deletion request failed")
                response.body.string()
            }
        }
    }

    private fun <T> request(path: String, method: String, read: (okhttp3.Response) -> T): T {
        val builder = Request.Builder().url("$host$path")
        val request = when (method) {
            "GET" -> builder.get().build()
            else -> error("Unsupported method")
        }
        return client.newCall(request).execute().use(read)
    }

    private fun <T> postJson(
        path: String,
        body: String,
        cookie: String? = null,
        read: (okhttp3.Response) -> T,
    ): T {
        val builder = Request.Builder()
            .url("$host$path")
            .post(body.toRequestBody("application/json".toMediaType()))
        if (cookie != null) builder.header("Cookie", cookie)
        return client.newCall(builder.build()).execute().use(read)
    }
}
// KNS <--
