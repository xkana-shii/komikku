// KUN -->
package mihon.core.migration.migrations

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import eu.kanade.domain.source.service.SourcePreferences
import komikun.hitomi.HitomiIdentity
import mihon.core.migration.Migration
import mihon.core.migration.MigrationContext
import tachiyomi.core.common.preference.getAndSet
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.source.repository.SourceMigrationRepository

/**
 * Moves the library of the pre-delegation in-app Hitomi source to the delegated Hitomi source
 * (the first delegated id, the same id the backup restore migration uses). Unlike the E-Hentai and
 * NHentai migrations, the old and new source can both already hold the same gallery: the merge
 * operation canonicalises the URL and folds the colliding rows, their children, user fields, merge
 * entries and saved searches instead of failing on `UNIQUE(source_id, remote_url)`.
 */
@Inject
@ContributesIntoSet(AppScope::class)
class DelegateHitomiMigration(
    private val sourceMigrationRepository: SourceMigrationRepository,
    private val sourcePreferences: SourcePreferences,
) : Migration {
    // KNS --> Komi-kun's 90; this fork already shipped MoveAutoScrollSettingsMigration at 90
    override val version: Float = 91f
    // KNS <--

    override suspend fun invoke(migrationContext: MigrationContext): Boolean = withIOContext {
        val delegatedId = HitomiIdentity.delegatedSourceId(HitomiIdentity.OLD_SOURCE_ID)
        sourceMigrationRepository.migrateHitomiSource(
            newId = delegatedId,
            oldId = HitomiIdentity.OLD_SOURCE_ID,
            // Queued history tombstones from pre-90 builds stay opaque: rewriting them here could
            // canonicalize an identity whose provenance was already lost.
            rewritePendingHistory = false,
        )

        val oldId = HitomiIdentity.OLD_SOURCE_ID.toString()
        if (oldId in sourcePreferences.pinnedSources.get()) {
            sourcePreferences.pinnedSources.getAndSet { pinned ->
                pinned.minus(oldId).plus(delegatedId.toString())
            }
        }
        return@withIOContext true
    }
}
// KUN <--
