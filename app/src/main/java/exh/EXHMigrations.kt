package exh

import eu.kanade.tachiyomi.data.backup.models.BackupFeed
import eu.kanade.tachiyomi.data.backup.models.BackupMergedEntry
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import exh.source.EH_OLD_ID
import exh.source.EH_SOURCE_ID
import exh.source.EXH_OLD_ID
import exh.source.EXH_SOURCE_ID
import exh.source.NHENTAI_OLD_ID
import exh.source.NHENTAI_SOURCE_ID
import komikun.hitomi.HitomiIdentity
import tachiyomi.domain.manga.model.Manga
import java.net.URI
import java.net.URISyntaxException

object EXHMigrations {

    /**
     * Migrate old source ID of delegated sources in old backup
     */
    fun migrateBackupEntry(manga: Manga): Manga {
        var newManga = manga
        if (newManga.source == NHENTAI_OLD_ID) {
            newManga = newManga.copy(
                // Migrate the old source to the delegated one
                source = NHENTAI_SOURCE_ID,
                // Migrate nhentai URLs
                url = getUrlWithoutDomain(newManga.url),
            )
        }

        // SY -->
        // Migrate the old Hitomi extension id to the delegated source
        // KUN -->
        if (newManga.source == HitomiIdentity.OLD_SOURCE_ID) {
            val (source, url) = HitomiIdentity.normalizeIdentity(newManga.source, newManga.url)
            newManga = newManga.copy(
                source = source,
                url = url,
            )
        }
        // KUN <--
        // SY <--

        // KMK -->
        // Allow importing of EHentai extension backups
        if (newManga.source == EH_OLD_ID) {
            newManga = newManga.copy(
                source = EH_SOURCE_ID,
            )
        }
        if (newManga.source == EXH_OLD_ID) {
            newManga = newManga.copy(
                source = EXH_SOURCE_ID,
            )
        }
        // KMK <--

        // KUN -->
        // A Hitomi backup from before the URL canonicalisation may carry the listing or
        // URL-import form; the restored entry has to land on the same key as the local row.
        if (HitomiIdentity.isHitomiSourceId(newManga.source)) {
            val (_, url) = HitomiIdentity.normalizeIdentity(newManga.source, newManga.url)
            newManga = newManga.copy(
                url = url,
            )
        }
        // KUN <--

        return newManga
    }

    // KUN -->
    /**
     * Moves the pre-delegation Hitomi source to the delegated source and canonicalises a Hitomi
     * URL, so a manga row, a merge reference and merge settings all key on the gallery URL.
     */
    fun migrateHitomiSourceAndUrl(source: Long, url: String): Pair<Long, String> =
        HitomiIdentity.normalizeIdentity(source, url)
    // KUN <--

    // KMK -->
    /**
     * Migrate old source ID of delegated sources in old backup
     */
    fun migrateBackupMergedEntry(mergeReference: BackupMergedEntry): BackupMergedEntry {
        val migrated = when (mergeReference.mangaSourceId) {
            NHENTAI_OLD_ID -> mergeReference.copy(
                mangaSourceId = NHENTAI_SOURCE_ID,
            )
            EH_OLD_ID -> mergeReference.copy(
                mangaSourceId = EH_SOURCE_ID,
            )
            EXH_OLD_ID -> mergeReference.copy(
                mangaSourceId = EXH_SOURCE_ID,
            )
            else -> mergeReference
        }
        // KUN -->
        val (source, url) = migrateHitomiSourceAndUrl(migrated.mangaSourceId, migrated.mangaUrl)
        return if (source == migrated.mangaSourceId && url == migrated.mangaUrl) {
            migrated
        } else {
            migrated.copy(mangaSourceId = source, mangaUrl = url)
        }
        // KUN <--
    }

    /**
     * Migrate old source ID of delegated sources in old backup
     */
    fun migrateBackupSavedSearch(savedSearch: BackupSavedSearch): BackupSavedSearch {
        return when (savedSearch.source) {
            NHENTAI_OLD_ID -> savedSearch.copy(
                source = NHENTAI_SOURCE_ID,
            )
            EH_OLD_ID -> savedSearch.copy(
                source = EH_SOURCE_ID,
            )
            EXH_OLD_ID -> savedSearch.copy(
                source = EXH_SOURCE_ID,
            )
            // KUN -->
            HitomiIdentity.OLD_SOURCE_ID -> savedSearch.copy(
                source = HitomiIdentity.delegatedSourceId(HitomiIdentity.OLD_SOURCE_ID),
            )
            // KUN <--
            else -> savedSearch
        }
    }

    /**
     * Migrate old source ID of delegated sources in old backup
     */
    fun migrateBackupFeed(feed: BackupFeed): BackupFeed {
        return when (feed.source) {
            NHENTAI_OLD_ID -> feed.copy(
                source = NHENTAI_SOURCE_ID,
            )
            EH_OLD_ID -> feed.copy(
                source = EH_SOURCE_ID,
            )
            EXH_OLD_ID -> feed.copy(
                source = EXH_SOURCE_ID,
            )
            // KUN -->
            HitomiIdentity.OLD_SOURCE_ID -> feed.copy(
                source = HitomiIdentity.delegatedSourceId(HitomiIdentity.OLD_SOURCE_ID),
            )
            // KUN <--
            else -> feed
        }
    }

    /**
     * Migrate old source ID of delegated sources in old backup
     */
    fun migrateSourceIds(oldSourceIds: Set<String>): Set<String> {
        var newSourceIds = oldSourceIds
        if (NHENTAI_OLD_ID.toString() in newSourceIds) {
            newSourceIds = newSourceIds.minus(NHENTAI_OLD_ID.toString())
                .plus(NHENTAI_SOURCE_ID.toString())
        }
        if (EH_OLD_ID.toString() in newSourceIds) {
            newSourceIds = newSourceIds.minus(EH_OLD_ID.toString())
                .plus(EH_SOURCE_ID.toString())
        }
        if (EXH_OLD_ID.toString() in newSourceIds) {
            newSourceIds = newSourceIds.minus(EXH_OLD_ID.toString())
                .plus(EXH_SOURCE_ID.toString())
        }
        // KUN -->
        val oldHitomiId = HitomiIdentity.OLD_SOURCE_ID.toString()
        if (oldHitomiId in newSourceIds) {
            newSourceIds = newSourceIds.minus(oldHitomiId)
                .plus(HitomiIdentity.delegatedSourceId(HitomiIdentity.OLD_SOURCE_ID).toString())
        }
        // KUN <--
        return newSourceIds
    }
    // KMK -->

    private fun getUrlWithoutDomain(orig: String): String {
        return try {
            val uri = URI(orig)
            var out = uri.path
            if (uri.query != null) {
                out += "?" + uri.query
            }
            if (uri.fragment != null) {
                out += "#" + uri.fragment
            }
            out
        } catch (_: URISyntaxException) {
            orig
        }
    }
}
