// KUN -->
package mihon.core.migration.migrations

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import mihon.core.migration.Migration
import mihon.core.migration.MigrationContext
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.source.repository.SourceMigrationRepository

/**
 * Cleans up Hitomi manga rows written after `75.sqm` canonicalised the old ones: every Hitomi
 * source id gets its colliding legacy-URL rows merged and every remaining URL moved to the
 * canonical gallery URL (per source id, never across different Hitomi language ids).
 *
 * Queued SyncYomi tombstones are opaque and are not rewritten here: a timestamped pending history
 * deletion keeps its recorded identity, while the repair migration clears the ambiguous entries
 * an older build could have left behind. Saved searches, feeds and source-category assignments are
 * untouched.
 *
 * A fresh install has nothing to clean, so the run is a no-op there and idempotent on a second run.
 */
@Inject
@ContributesIntoSet(AppScope::class)
class HitomiCleanupMigration(
    private val sourceMigrationRepository: SourceMigrationRepository,
) : Migration {
    // KNS --> Komi-kun's 91; shifted after DelegateHitomiMigration (91 here)
    override val version: Float = 92f
    // KNS <--

    override suspend fun invoke(migrationContext: MigrationContext): Boolean = withIOContext {
        sourceMigrationRepository.canonicalizeHitomiUrls()
        true
    }
}
// KUN <--
