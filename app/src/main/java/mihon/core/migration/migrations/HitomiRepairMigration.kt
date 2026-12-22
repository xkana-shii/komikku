// KUN -->
package mihon.core.migration.migrations

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.sync.chapterKeyOf
import eu.kanade.tachiyomi.data.sync.mangaKeyOf
import eu.kanade.tachiyomi.data.sync.parsePendingChapterDeletion
import eu.kanade.tachiyomi.data.sync.parsePendingMangaDeletion
import komikun.hitomi.HitomiIdentity
import mihon.core.migration.Migration
import mihon.core.migration.MigrationContext
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.source.repository.SourceMigrationRepository

/**
 * Repairs the state a failed or partially applied Hitomi migration can leave behind.
 *
 * Run independently of the normal migration chain (`runsAfterFailure`), so it still executes when
 * [HitomiCleanupMigration] (or the source delegation before it) failed:
 *
 * - canonicalises the Hitomi manga rows per delegated source id and folds any residual old in-app
 *   Hitomi source (`6910`) rows into the first delegated source with the same merge rules as
 *   [DelegateHitomiMigration], without rewriting queued tombstones;
 * - clears pending SyncYomi manga/chapter queue entries that name a Hitomi source id, in both raw
 *   and timed encodings, exactly once: their provenance was lost before the fix, so replaying them
 *   could delete the wrong alias. An app-state marker records the quarantine, so later reruns (while
 *   an earlier migration keeps failing) preserve post-fix entries. Non-Hitomi and unreadable entries
 *   stay untouched;
 * - drops untimed/ambiguous Hitomi `pending_history_deletion` rows (`removed_at_ms <= 0`) while
 *   preserving trustworthy timestamped Hitomi history tombstones as-is, with no identity rewriting.
 *   The result is verified and a row that could not be cleared fails the migration.
 *
 * Every step is idempotent and preserves the sync version/timestamp state (the merge triggers are
 * dropped and recreated around the manga row changes, exactly like the cleanup migration).
 */
@Inject
@ContributesIntoSet(AppScope::class)
class HitomiRepairMigration(
    private val sourceMigrationRepository: SourceMigrationRepository,
    private val syncPreferences: SyncPreferences,
    private val historyRepository: HistoryRepository,
) : Migration {
    override val version: Float = 93f

    // A repair is independent of the normal chain: a failed earlier migration must still leave
    // the user's rows and tombstones repaired, while the failed version stays pending for retry.
    override val runsAfterFailure: Boolean = true

    override suspend fun invoke(migrationContext: MigrationContext): Boolean = withIOContext {
        // Canonicalises every Hitomi source id (including a residual old-in-app id under itself),
        // then folds residual old in-app rows into the first delegated source. Pending tombstones
        // are deliberately not rewritten by either step.
        sourceMigrationRepository.canonicalizeHitomiUrls()
        val delegatedId = HitomiIdentity.delegatedSourceId(HitomiIdentity.OLD_SOURCE_ID)
        sourceMigrationRepository.migrateHitomiSource(
            newId = delegatedId,
            oldId = HitomiIdentity.OLD_SOURCE_ID,
            rewritePendingHistory = false,
        )

        // One-time quarantine under the tombstone lock: the marker makes later reruns leave queues
        // written by the fixed build alone.
        syncPreferences.quarantinePreFixHitomiTombstones(
            manga = ::clearHitomiPendingMangaKeys,
            chapters = ::clearHitomiPendingChapterKeys,
        )
        clearUnsafePendingHistoryDeletions()
    }

    private fun clearHitomiPendingMangaKeys(entries: Set<String>): Set<String> =
        entries.filterNotTo(mutableSetOf()) { encoded ->
            val deletion = parsePendingMangaDeletion(encoded) ?: return@filterNotTo false
            val (sourceId, _) = mangaKeyOf(deletion.key) ?: return@filterNotTo false
            HitomiIdentity.isHitomiSourceId(sourceId)
        }

    private fun clearHitomiPendingChapterKeys(entries: Set<String>): Set<String> =
        entries.filterNotTo(mutableSetOf()) { encoded ->
            val deletion = parsePendingChapterDeletion(encoded) ?: return@filterNotTo false
            val tombstone = chapterKeyOf(deletion.key) ?: return@filterNotTo false
            HitomiIdentity.isHitomiSourceId(tombstone.sourceId)
        }

    private suspend fun clearUnsafePendingHistoryDeletions(): Boolean {
        val dropIds = unsafePendingHistoryDeletionIds()
        if (dropIds.isEmpty()) return true
        historyRepository.clearPendingHistoryDeletion(dropIds)
        // The repository swallows storage failures, so verify the rows are actually gone: a repair
        // that could not clear them must fail and be retried instead of reporting success.
        return unsafePendingHistoryDeletionIds().isEmpty()
    }

    private suspend fun unsafePendingHistoryDeletionIds(): List<Long> {
        val dropIds = mutableListOf<Long>()
        var afterId = 0L
        while (true) {
            val page = historyRepository.getPendingHistoryDeletions(
                limit = HISTORY_PAGE_SIZE,
                afterId = afterId,
            )
            if (page.isEmpty()) break
            page.forEach { row ->
                if (row.removedAtMs <= 0L && HitomiIdentity.isHitomiSourceId(row.sourceId)) {
                    dropIds += row.id
                }
            }
            afterId = page.last().id
            if (page.size < HISTORY_PAGE_SIZE) break
        }
        return dropIds
    }

    private companion object {
        const val HISTORY_PAGE_SIZE = 500
    }
}
// KUN <--
