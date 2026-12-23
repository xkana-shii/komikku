package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupSyncItem
import eu.kanade.tachiyomi.data.sync.ITEM_KIND_SOURCE_CATEGORY
import eu.kanade.tachiyomi.data.sync.sourceCategoryItemKey
import komikun.sync.StagedBackup
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File

// KUN -->
/**
 * The v2 staged upload transform ([stageV2Upload]): what it drops from a staged payload and what
 * it preserves. The transform re-stages the payload one entry at a time — a [StagedBackup] in, a
 * [StagedBackup] out, the entries read off disk as a flow — so the library is never held as a
 * list; that shape is what keeps the transform streaming (a `.toList()` over the entries would
 * materialise the whole library), and these tests pin the transform's semantics on top of it.
 */
class SyncYomiUploadTransformTest {

    private fun stagedOf(backup: Backup): StagedBackup {
        val destination = File.createTempFile("v2-upload-input", ".proto")
        return StagedBackup.stageBackup(backup, destination, ProtoBuf)
    }

    private fun entriesOf(staged: StagedBackup): List<BackupManga> {
        val entries = mutableListOf<BackupManga>()
        staged.readEntries { entries += it }
        return entries
    }

    private suspend fun transform(input: StagedBackup, deletedSourceCategoryUids: Set<Long>): StagedBackup {
        val destination = File.createTempFile("v2-upload-output", ".proto")
        return try {
            stageV2Upload(input, deletedSourceCategoryUids, destination, ProtoBuf)
        } catch (e: Throwable) {
            destination.delete()
            throw e
        }
    }

    @Test
    fun `the v2 upload transform drops the reset history rows and keeps the live ones`() = runTest {
        val input = stagedOf(
            Backup(
                backupManga = listOf(
                    BackupManga(source = 1, url = "/tombstoned", title = "Tombstoned").apply {
                        // The reset row (lastRead = 0) already travels as a history tombstone;
                        // sending it as a row too would lose the server's version-first merge.
                        history = listOf(
                            BackupHistory(url = "/tombstoned", lastRead = 0, readDuration = 5),
                            BackupHistory(url = "/tombstoned", lastRead = 12345, readDuration = 7),
                        )
                    },
                    BackupManga(source = 1, url = "/untouched", title = "Untouched").apply {
                        history = listOf(BackupHistory(url = "/untouched", lastRead = 777, readDuration = 3))
                    },
                ),
            ),
        )
        try {
            val transformed = transform(input, emptySet())
            try {
                val entries = entriesOf(transformed)
                // Both entries survive; only the reset row is dropped from the first one's history.
                assertEquals(listOf("/tombstoned", "/untouched"), entries.map { it.url })
                assertEquals(listOf(12345L), entries[0].history.map { it.lastRead })
                assertEquals(listOf(777L), entries[1].history.map { it.lastRead })
                // The dropped row's duration does not leak into the kept one: the entry whose
                // reset row was dropped keeps its own row's duration (7, not the dropped 5),
                // and the untouched entry keeps its own too.
                assertEquals(7L, entries[0].history.single().readDuration)
                assertEquals(3L, entries[1].history.single().readDuration)
            } finally {
                transformed.close()
            }
        } finally {
            input.close()
        }
    }

    @Test
    fun `the v2 upload transform drops the items of the tombstoned source categories only`() = runTest {
        val input = stagedOf(
            Backup(
                syncItems = listOf(
                    BackupSyncItem(
                        kind = ITEM_KIND_SOURCE_CATEGORY,
                        key = sourceCategoryItemKey(42),
                        version = 1,
                        modifiedAt = 100,
                        payload = "deleted-category".toByteArray(),
                    ),
                    BackupSyncItem(
                        kind = ITEM_KIND_SOURCE_CATEGORY,
                        key = sourceCategoryItemKey(7),
                        version = 2,
                        modifiedAt = 200,
                        payload = "kept-category".toByteArray(),
                    ),
                    BackupSyncItem(kind = "sy.other", key = "other", version = 3, modifiedAt = 300),
                ),
            ),
        )
        try {
            // The run also tombstones source category 42: its item must not ride the upload,
            // or the server would recreate the row the tombstone removes.
            val transformed = transform(input, setOf(42L))
            try {
                val keys = transformed.metadata.syncItems.map { it.key }
                assertEquals(listOf(sourceCategoryItemKey(7), "other"), keys)
                // The kept items keep their own version and payload.
                val kept = transformed.metadata.syncItems.single { it.key == sourceCategoryItemKey(7) }
                assertEquals(2L, kept.version)
                assertEquals("kept-category".toByteArray().toList(), kept.payload.toList())
            } finally {
                transformed.close()
            }
        } finally {
            input.close()
        }
    }

    @Test
    fun `the v2 upload transform preserves the rest of the metadata`() = runTest {
        val input = stagedOf(
            Backup(
                backupCategories = listOf(BackupCategory(name = "Reading", order = 1)),
                backupManga = listOf(BackupManga(source = 1, url = "/manga/1", title = "One manga")),
            ),
        )
        try {
            val transformed = transform(input, emptySet())
            try {
                // The metadata outside `syncItems` is the input's, untouched. (BackupCategory is
                // not a data class, so the fields are compared individually.)
                val categories = transformed.metadata.backupCategories
                assertEquals(1, categories.size)
                assertEquals("Reading", categories[0].name)
                assertEquals(1L, categories[0].order)
                // The entries ride through unchanged (no tombstoned history here).
                assertEquals(listOf("/manga/1"), entriesOf(transformed).map { it.url })
            } finally {
                transformed.close()
            }
        } finally {
            input.close()
        }
    }
}
// KUN <--
