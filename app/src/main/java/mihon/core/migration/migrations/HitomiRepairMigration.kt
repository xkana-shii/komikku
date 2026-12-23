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
import logcat.LogPriority
import mihon.core.migration.Migration
import mihon.core.migration.MigrationContext
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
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
    private val preferenceStore: PreferenceStore,
) : Migration {
    override val version: Float = 93f

    // A repair is independent of the normal chain: a failed earlier migration must still leave
    // the user's rows and tombstones repaired, while the failed version stays pending for retry.
    override val runsAfterFailure: Boolean = true

    // The heavy data repair and the history-tombstone scan are recorded per launch's
    // `migrationContext.previousVersion` (the stored migration version captured when the launch
    // started; app-state only). While an earlier migration keeps failing, the stored version
    // repeats, so reruns with the same previous version skip the expensive work. A later launch
    // whose stored version has advanced (for example because a repair failure kept the target from
    // completing) reruns once against the new state. A normal migration succeeding later in the
    // same launch does not change this context: 90f/91f already canonicalise/fold/clean, so the
    // repair's extra pass is redundant for that transition and intentionally not repeated
    // in-process.
    private val dataRepairVersion = preferenceStore.getInt(
        Preference.appStateKey("migration_hitomi_repair_data_version"),
        -1,
    )
    private val historyRepairVersion = preferenceStore.getInt(
        Preference.appStateKey("migration_hitomi_repair_history_version"),
        -1,
    )

    override suspend fun invoke(migrationContext: MigrationContext): Boolean = withIOContext {
        val repairVersion = migrationContext.previousVersion
        if (dataRepairVersion.get() < repairVersion) {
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
            dataRepairVersion.set(repairVersion)
        }

        // One-time quarantine under the tombstone lock: the marker makes later reruns leave queues
        // written by the fixed build alone.
        syncPreferences.quarantinePreFixHitomiTombstones(
            manga = ::clearHitomiPendingMangaKeys,
            chapters = ::clearHitomiPendingChapterKeys,
        )
        if (historyRepairVersion.get() < repairVersion) {
            clearUnsafePendingHistoryDeletions(repairVersion)
        } else {
            true
        }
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

    private suspend fun clearUnsafePendingHistoryDeletions(repairVersion: Int): Boolean {
        val dropIds = unsafePendingHistoryDeletionIds()
        if (dropIds.isNotEmpty()) {
            historyRepository.clearPendingHistoryDeletion(dropIds)
            // The repository swallows storage failures, so verify the rows are actually gone: a
            // repair that could not clear them must fail and be retried instead of reporting
            // success. The marker stays unset so the next launch retries only this scan.
            val remaining = unsafePendingHistoryDeletionIds()
            if (remaining.isNotEmpty()) {
                logcat(LogPriority.ERROR) {
                    "Hitomi repair could not clear ${remaining.size} unsafe pending history deletion row(s)"
                }
                return false
            }
        }
        historyRepairVersion.set(repairVersion)
        return true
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
