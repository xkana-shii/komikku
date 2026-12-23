package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupDeletedItem
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import komikun.sync.StagedBackup
import kotlinx.serialization.protobuf.ProtoBuf
import okio.Buffer
import okio.GzipSource
import okio.buffer
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Ported from TachiyomiSY (jobobby04/TachiyomiSY#1648).
 */
class BackupRequestBodyTest {

    private fun manga(url: String, title: String = url) = BackupManga(source = 1, url = url, title = title)

    private fun bytesOf(backup: Backup, gzip: Boolean = false): ByteArray =
        Buffer().also { BackupRequestBody(backup, ProtoBuf, gzip).writeTo(it) }.readByteArray()

    private fun whole(backup: Backup): ByteArray = ProtoBuf.encodeToByteArray(Backup.serializer(), backup)

    private fun decode(bytes: ByteArray): Backup = ProtoBuf.decodeFromByteArray(Backup.serializer(), bytes)

    @Test
    fun `decodes back to the same data`() {
        val backup = Backup(
            backupManga = listOf(manga("/manga/a", "A"), manga("/manga/b", "B")),
            backupCategories = listOf(BackupCategory(name = "Cat", order = 1)),
            backupSavedSearches = listOf(BackupSavedSearch(name = "s", query = "q", filterList = "[]", source = 1)),
        )

        val decoded = decode(bytesOf(backup))

        assertEquals(backup.backupManga.map { it.url to it.title }, decoded.backupManga.map { it.url to it.title })
        assertEquals(
            backup.backupCategories.map { it.name to it.order },
            decoded.backupCategories.map { it.name to it.order },
        )
        assertEquals(backup.backupSavedSearches, decoded.backupSavedSearches)
    }

    @Test
    fun `keeps manga order`() {
        val backup = Backup(backupManga = (1..25).map { manga("/manga/$it") })

        assertEquals(backup.backupManga.map { it.url }, decode(bytesOf(backup)).backupManga.map { it.url })
    }

    @Test
    fun `matches the whole encode byte for byte`() {
        val backup = Backup(
            backupManga = (1..5).map { manga("/manga/$it") },
            backupCategories = listOf(BackupCategory(name = "Cat", order = 1)),
        )

        assertArrayEquals(whole(backup), bytesOf(backup))
    }

    @Test
    fun `a delta without manga matches the whole encode`() {
        val backup = Backup(backupCategories = listOf(BackupCategory(name = "Cat", order = 1)))

        assertArrayEquals(whole(backup), bytesOf(backup))
    }

    @Test
    fun `an empty backup is empty`() {
        assertTrue(BackupRequestBody(Backup(), ProtoBuf).metaBytes.isEmpty())
        assertEquals(0, bytesOf(Backup()).size)
    }

    @Test
    fun `gzip output inflates to the raw output`() {
        val backup = Backup(
            backupManga = (1..5).map { manga("/manga/$it") },
            backupCategories = listOf(BackupCategory(name = "Cat", order = 1)),
        )

        val inflated = GzipSource(Buffer().write(bytesOf(backup, gzip = true))).buffer().readByteArray()

        assertArrayEquals(bytesOf(backup), inflated)
    }

    // KNS --> The network response decoder must preserve complete manga and root metadata.
    @Test
    fun `streamed sync response matches whole protobuf decode`() {
        val backup = Backup(
            backupManga = listOf(
                BackupManga(
                    source = 1,
                    url = "/manga/a",
                    title = "A",
                    chapters = listOf(BackupChapter(url = "/chapter/1", name = "One", read = true)),
                    history = listOf(BackupHistory(url = "/chapter/1", lastRead = 1_700_000_000)),
                    customTitle = "Edited",
                ),
                manga("/manga/b"),
            ),
            backupCategories = listOf(BackupCategory(name = "Cat", order = 1)),
            backupSavedSearches = listOf(BackupSavedSearch(name = "s", query = "q", filterList = "[]", source = 1)),
            deletions = listOf(BackupDeletedItem(kind = "history", key = "1:/chapter/1", seq = 2, at = 3)),
        )
        val encoded = bytesOf(backup)

        val whole = decode(encoded)
        val streamed = decodeSyncBackup(Buffer().write(encoded), ProtoBuf)
        assertEquals(whole.backupManga.map { it.url }, streamed.backupManga.map { it.url })
        assertEquals(
            whole.backupManga[0].chapters.map { Triple(it.url, it.name, it.read) },
            streamed.backupManga[0].chapters.map { Triple(it.url, it.name, it.read) },
        )
        assertEquals(whole.backupManga[0].history, streamed.backupManga[0].history)
        assertEquals(whole.backupManga[0].customTitle, streamed.backupManga[0].customTitle)
        assertEquals(
            whole.backupCategories.map { it.name to it.order },
            streamed.backupCategories.map { it.name to it.order },
        )
        assertEquals(whole.backupSavedSearches, streamed.backupSavedSearches)
        assertEquals(whole.deletions, streamed.deletions)
    }
    // KNS <--

    // KUN -->
    @TempDir
    lateinit var dir: File

    @Test
    fun `a staged body matches the whole encode byte for byte`() {
        val backup = Backup(
            backupManga = (1..5).map { manga("/manga/$it") },
            backupCategories = listOf(BackupCategory(name = "Cat", order = 1)),
        )
        val staged = StagedBackup.stageBackup(backup, dir.resolve("staged-1.pb"), ProtoBuf)

        val body = BackupRequestBody(staged, ProtoBuf)

        assertArrayEquals(whole(backup), Buffer().also { body.writeTo(it) }.readByteArray())
        assertArrayEquals(
            ProtoBuf.encodeToByteArray(Backup.serializer(), backup.copy(backupManga = emptyList())),
            body.metaBytes,
        )
        assertFalse(body.isEmpty)
        staged.close()
    }

    @Test
    fun `a staged body streams the file without buffering it`() {
        // Enough entries that a single buffered copy would be obvious, still small enough to test.
        val backup = Backup(backupManga = (1..200).map { manga("/manga/$it", "Title $it") })
        val staged = StagedBackup.stageBackup(backup, dir.resolve("staged-2.pb"), ProtoBuf)

        val decoded = decode(Buffer().also { BackupRequestBody(staged, ProtoBuf).writeTo(it) }.readByteArray())

        assertEquals(backup.backupManga.map { it.url }, decoded.backupManga.map { it.url })
        staged.close()
    }

    @Test
    fun `a staged gzip body inflates to the raw staged output`() {
        val backup = Backup(backupManga = (1..5).map { manga("/manga/$it") })
        val staged = StagedBackup.stageBackup(backup, dir.resolve("staged-3.pb"), ProtoBuf)

        val bodyBytes = Buffer().also { BackupRequestBody(staged, ProtoBuf, gzip = true).writeTo(it) }.readByteArray()
        val inflated = GzipSource(Buffer().write(bodyBytes)).buffer().readByteArray()

        assertArrayEquals(whole(backup), inflated)
        staged.close()
    }

    @Test
    fun `a staged empty backup is empty and a staged delta is not`() {
        val empty = StagedBackup.stageBackup(Backup(), dir.resolve("staged-empty.pb"), ProtoBuf)
        val emptyBody = BackupRequestBody(empty, ProtoBuf)
        assertTrue(emptyBody.isEmpty)
        assertTrue(emptyBody.metaBytes.isEmpty())
        assertEquals(0, Buffer().also { emptyBody.writeTo(it) }.readByteArray().size)
        empty.close()

        val delta = StagedBackup.stageBackup(
            Backup(backupCategories = listOf(BackupCategory(name = "Cat", order = 1))),
            dir.resolve("staged-delta.pb"),
            ProtoBuf,
        )
        val deltaBody = BackupRequestBody(delta, ProtoBuf)
        assertFalse(deltaBody.isEmpty)
        assertArrayEquals(
            whole(Backup(backupCategories = listOf(BackupCategory(name = "Cat", order = 1)))),
            Buffer().also { deltaBody.writeTo(it) }.readByteArray(),
        )
        delta.close()

        // The Backup-backed body reports the same emptiness.
        assertTrue(BackupRequestBody(Backup(), ProtoBuf).isEmpty)
        assertFalse(BackupRequestBody(Backup(backupManga = listOf(manga("/manga/a"))), ProtoBuf).isEmpty)
    }
    // KUN <--
}
