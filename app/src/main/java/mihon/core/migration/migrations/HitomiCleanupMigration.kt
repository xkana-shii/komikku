// KUN -->
package mihon.core.migration.migrations

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.sync.PendingMangaDeletion
import eu.kanade.tachiyomi.data.sync.chapterKeyOf
import eu.kanade.tachiyomi.data.sync.chapterTombstoneKey
import eu.kanade.tachiyomi.data.sync.mangaKeyOf
import eu.kanade.tachiyomi.data.sync.parsePendingMangaDeletion
import komikun.hitomi.HitomiIdentity
import mihon.core.migration.Migration
import mihon.core.migration.MigrationContext
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.source.repository.SourceMigrationRepository

/**
 * Cleans up Hitomi rows written after `75.sqm` canonicalised the old ones: every Hitomi source id
 * gets its colliding legacy-URL rows merged and every remaining URL moved to the canonical gallery
 * URL (per source id, never across different Hitomi language ids), and queued history tombstones
 * are folded the same way. Queued SyncYomi manga/chapter deletion keys are re-keyed to the
 * canonical Hitomi identity while leaving non-Hitomi and unreadable entries untouched.
 *
 * A fresh install has nothing to clean, so the run is a no-op there and idempotent on a second run.
 */
@Inject
@ContributesIntoSet(AppScope::class)
class HitomiCleanupMigration(
    private val sourceMigrationRepository: SourceMigrationRepository,
    private val syncPreferences: SyncPreferences,
) : Migration {
    // KNS --> Komi-kun's 91; shifted after DelegateHitomiMigration (91 here)
    override val version: Float = 92f
    // KNS <--

    override suspend fun invoke(migrationContext: MigrationContext): Boolean = withIOContext {
        sourceMigrationRepository.canonicalizeHitomiUrls()
        // Read-normalize-write under the tombstone lock so a concurrent queue edit is not lost.
        syncPreferences.rewritePendingTombstones(
            manga = ::normalizePendingMangaKeys,
            chapters = ::normalizePendingChapterKeys,
        )
        return@withIOContext true
    }

    private fun normalizePendingMangaKeys(entries: Set<String>): Set<String> {
        val untouched = mutableSetOf<String>()
        val normalizedByKey = mutableMapOf<String, PendingMangaDeletion>()
        entries.forEach { encoded ->
            val deletion = parsePendingMangaDeletion(encoded)
            val keyParts = deletion?.key?.let(::mangaKeyOf)
            if (deletion == null || keyParts == null) {
                untouched += encoded
                return@forEach
            }
            val (sourceId, mangaUrl) = keyParts
            if (!HitomiIdentity.isHitomiSourceId(sourceId)) {
                untouched += encoded
                return@forEach
            }
            val (normalizedSourceId, normalizedUrl) = HitomiIdentity.normalizeIdentity(sourceId, mangaUrl)
            val normalized = PendingMangaDeletion(
                key = "$normalizedSourceId|$normalizedUrl",
                atSeconds = deletion.atSeconds,
            )
            // A normalized key can collide with an entry that was already canonical; keep the
            // latest timed deletion so the queue never drops a newer removal.
            val existing = normalizedByKey[normalized.key]
            if (existing == null || normalized.isNewerThan(existing)) {
                normalizedByKey[normalized.key] = normalized
            }
        }
        return untouched + normalizedByKey.values.mapTo(mutableSetOf()) { it.encode() }
    }

    private fun PendingMangaDeletion.isNewerThan(other: PendingMangaDeletion): Boolean =
        (atSeconds ?: Long.MIN_VALUE) > (other.atSeconds ?: Long.MIN_VALUE)

    private fun normalizePendingChapterKeys(entries: Set<String>): Set<String> {
        val untouched = mutableSetOf<String>()
        val normalizedKeys = mutableSetOf<String>()
        entries.forEach { encoded ->
            val tombstone = chapterKeyOf(encoded)
            if (tombstone == null || !HitomiIdentity.isHitomiSourceId(tombstone.sourceId)) {
                untouched += encoded
                return@forEach
            }
            val (normalizedSourceId, normalizedMangaUrl) = HitomiIdentity.normalizeIdentity(
                tombstone.sourceId,
                tombstone.mangaUrl,
            )
            normalizedKeys += chapterTombstoneKey(
                sourceId = normalizedSourceId,
                mangaUrl = normalizedMangaUrl,
                chapterUrl = tombstone.chapterUrl,
            )
        }
        return untouched + normalizedKeys
    }
}
// KUN <--
