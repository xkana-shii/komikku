package komikun.hitomi

import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupMergeSettings
import eu.kanade.tachiyomi.data.backup.models.BackupMergedEntry
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HitomiBackupCoalescingTest {

    private val delegated = HitomiIdentity.SOURCE_IDS.first()
    private val english = HitomiIdentity.SOURCE_IDS[1]
    private val canonical = "https://hitomi.la/galleries/123.html"
    private val legacyUrl = "/doujinshi/slug-123.html"

    private fun chapter(
        url: String,
        read: Boolean = false,
        bookmark: Boolean = false,
        lastPageRead: Long = 0,
        version: Long = 0,
        lastModifiedAt: Long = 0,
        name: String = url,
    ) = BackupChapter(
        url = url,
        name = name,
        read = read,
        bookmark = bookmark,
        lastPageRead = lastPageRead,
        version = version,
        lastModifiedAt = lastModifiedAt,
    )

    private fun history(url: String, lastRead: Long, duration: Long = 0) =
        BackupHistory(url = url, lastRead = lastRead, readDuration = duration)

    @Test
    fun `legacy and canonical duplicates coalesce into one canonical record preserving position`() {
        val stale = BackupManga(
            source = HitomiIdentity.OLD_SOURCE_ID,
            url = legacyUrl,
            title = "Stale legacy",
            favorite = false,
            favoriteModifiedAt = 50L,
            version = 2,
            lastModifiedAt = 20,
            chapterFlags = 7,
            notes = "stale notes",
            chapters = listOf(
                chapter("/c1", read = false, bookmark = false, lastPageRead = 1, version = 1, name = "Stale c1"),
                chapter("/c3", read = true, version = 1, name = "c3"),
            ),
            history = listOf(history("/h1", lastRead = 0, duration = 999), history("/h3", lastRead = 5)),
            categories = listOf(2, 3),
            dateAdded = 0,
        )
        val live = BackupManga(
            source = delegated,
            url = canonical,
            title = "Live canonical",
            favorite = true,
            favoriteModifiedAt = 100L,
            version = 5,
            lastModifiedAt = 100,
            chapterFlags = 1,
            notes = "live notes",
            customTitle = "Custom live",
            chapters = listOf(
                chapter(
                    "/c1",
                    read = true,
                    bookmark = true,
                    lastPageRead = 10,
                    version = 3,
                    lastModifiedAt = 30,
                    name = "Live c1",
                ),
            ),
            history = listOf(history("/h1", lastRead = 1_000, duration = 60), history("/h2", lastRead = 2_000)),
            categories = listOf(1, 2),
            dateAdded = 500,
        )
        val nonHitomi = BackupManga(source = 42L, url = "/same", title = "Non-Hitomi")
        val nonHitomiDuplicate = BackupManga(source = 42L, url = "/same", title = "Non-Hitomi duplicate")

        val result = coalesceHitomiBackupMangas(
            listOf(nonHitomi, stale, nonHitomiDuplicate, live),
        )

        assertEquals(3, result.size)
        assertSame(nonHitomi, result[0])
        assertSame(nonHitomiDuplicate, result[2])
        val merged = result[1]
        assertEquals(delegated, merged.source)
        assertEquals(canonical, merged.url)
        // All non-merged fields come from the version/time winner only, never ORed across copies.
        assertEquals("Live canonical", merged.title)
        assertEquals("Custom live", merged.customTitle)
        assertEquals(1, merged.chapterFlags)
        assertEquals("live notes", merged.notes)
        assertEquals(5L, merged.version)
        assertEquals(100L, merged.lastModifiedAt)
        assertEquals(listOf(2L, 3L, 1L), merged.categories)
        // Favorite merges by later favorite change and keeps the favorite on a tie.
        assertTrue(merged.favorite)
        assertEquals(100L, merged.favoriteModifiedAt)
        assertEquals(500L, merged.dateAdded)

        val c1 = merged.chapters.first()
        assertEquals("/c1", c1.url)
        assertTrue(c1.read)
        assertTrue(c1.bookmark)
        assertEquals(10L, c1.lastPageRead)
        assertEquals(3L, c1.version)
        assertEquals(30L, c1.lastModifiedAt)
        assertEquals("Live c1", c1.name)

        assertEquals(listOf("/c1", "/c3"), merged.chapters.map { it.url })
        // First-occurrence order across the stale-then-live inputs.
        assertEquals(listOf("/h1", "/h3", "/h2"), merged.history.map { it.url })
        val h1 = merged.history.single { it.url == "/h1" }
        // The stale zero-read copy must not erase the live read or lend its duration.
        assertEquals(1_000L, h1.lastRead)
        assertEquals(60L, h1.readDuration)

        assertNotSame(stale.chapters.first(), merged.chapters.first())
        assertNotSame(live.chapters.single(), merged.chapters.first())
        // The inputs are untouched.
        assertEquals(HitomiIdentity.OLD_SOURCE_ID, stale.source)
        assertEquals(legacyUrl, stale.url)
        assertEquals(7, stale.chapterFlags)
        assertFalse(stale.chapters.first().read)
        assertEquals(999L, stale.history.first().readDuration)
        assertEquals(listOf(2L, 3L), stale.categories)
        assertEquals(canonical, live.url)
        assertTrue(live.chapters.single().read)
    }

    @Test
    fun `single canonical hitomi entry is returned as the same instance`() {
        val canonicalManga = BackupManga(
            source = delegated,
            url = canonical,
            title = "Canonical",
            chapters = listOf(chapter("/c1")),
            history = listOf(history("/h1", 10)),
        )

        val result = coalesceHitomiBackupMangas(listOf(canonicalManga))

        assertSame(canonicalManga, result.single())
    }

    @Test
    fun `single legacy hitomi entry is a shallow identity-normalized copy sharing lists`() {
        val legacy = BackupManga(
            source = HitomiIdentity.OLD_SOURCE_ID,
            url = legacyUrl,
            title = "Legacy",
            chapters = listOf(chapter("/c1")),
            history = listOf(history("/h1", 10)),
        )

        val result = coalesceHitomiBackupMangas(listOf(legacy))

        val merged = result.single()
        assertNotSame(legacy, merged)
        assertEquals(delegated, merged.source)
        assertEquals(canonical, merged.url)
        assertEquals("Legacy", merged.title)
        // The shallow copy shares the chapter and history lists and their objects; it never
        // rebuilds them for a singleton.
        assertSame(legacy.chapters, merged.chapters)
        assertSame(legacy.chapters.single(), merged.chapters.single())
        assertSame(legacy.history, merged.history)
        assertSame(legacy.history.single(), merged.history.single())
        // Inputs are untouched.
        assertEquals(HitomiIdentity.OLD_SOURCE_ID, legacy.source)
        assertEquals(legacyUrl, legacy.url)
    }

    @Test
    fun `non-hitomi entries are returned as the same instances without copying`() {
        val first = BackupManga(source = 42L, url = "/same", title = "One")
        val second = BackupManga(source = 42L, url = "/same", title = "Two")

        val result = coalesceHitomiBackupMangas(listOf(first, second))

        assertEquals(2, result.size)
        assertSame(first, result[0])
        assertSame(second, result[1])
    }

    @Test
    fun `different hitomi language sources stay separate`() {
        val all = BackupManga(source = delegated, url = canonical, title = "All")
        val en = BackupManga(source = english, url = legacyUrl, title = "English")

        val result = coalesceHitomiBackupMangas(listOf(all, en))

        assertEquals(2, result.size)
        assertSame(all, result[0])
        assertEquals(delegated to canonical, result[0].source to result[0].url)
        assertNotSame(en, result[1])
        assertEquals(english to canonical, result[1].source to result[1].url)
        assertSame(en.chapters, result[1].chapters)
        assertSame(en.history, result[1].history)
    }

    @Test
    fun `duplicate chapters union and merge flags without losing state`() {
        val first = BackupManga(
            source = delegated,
            url = canonical,
            chapters = listOf(
                chapter("/c1", read = true, bookmark = false, lastPageRead = 7, version = 2, name = "First"),
                chapter("/c2", read = false, version = 4, name = "Second only"),
            ),
        )
        val second = BackupManga(
            source = delegated,
            url = legacyUrl,
            chapters = listOf(
                chapter("/c1", read = false, bookmark = true, lastPageRead = 12, version = 3, name = "Second"),
                chapter("/c3", read = true, version = 1, name = "Third"),
            ),
        )

        val merged = coalesceHitomiBackupMangas(listOf(first, second)).single()

        assertEquals(listOf("/c1", "/c2", "/c3"), merged.chapters.map { it.url })
        val c1 = merged.chapters.first()
        assertTrue(c1.read)
        assertTrue(c1.bookmark)
        assertEquals(12L, c1.lastPageRead)
        assertEquals(3L, c1.version)
        assertEquals("Second", c1.name)
        // The inputs were not mutated.
        assertTrue(first.chapters.first().read)
        assertFalse(first.chapters.first().bookmark)
        assertFalse(second.chapters.first().read)
        assertTrue(second.chapters.first().bookmark)
    }

    @Test
    fun `history keeps the later read and its duration and unions urls in order`() {
        val live = BackupManga(
            source = delegated,
            url = canonical,
            history = listOf(
                history("/h1", lastRead = 500, duration = 30),
                history("/h2", lastRead = 200, duration = 10),
            ),
        )
        val stale = BackupManga(
            source = delegated,
            url = legacyUrl,
            history = listOf(
                history("/h1", lastRead = 100, duration = 500),
                history("/h2", lastRead = 200, duration = 40),
                history("/h3", lastRead = 50),
            ),
        )

        val merged = coalesceHitomiBackupMangas(listOf(live, stale)).single()

        assertEquals(listOf("/h1", "/h2", "/h3"), merged.history.map { it.url })
        assertEquals(500L, merged.history[0].lastRead)
        assertEquals(30L, merged.history[0].readDuration)
        // The canonical entry is higher authority, so its duration is kept over the stale legacy copy.
        assertEquals(200L, merged.history[1].lastRead)
        assertEquals(10L, merged.history[1].readDuration)
        assertEquals(50L, merged.history[2].lastRead)
    }

    @Test
    fun `winner history tombstone suppresses a stale duplicate live read`() {
        val winner = BackupManga(
            source = delegated,
            url = canonical,
            version = 5,
            lastModifiedAt = 100,
            history = listOf(
                history("/h1", lastRead = 0, duration = 5),
                history("/h2", lastRead = 0, duration = 7),
            ),
        )
        val stale = BackupManga(
            source = HitomiIdentity.OLD_SOURCE_ID,
            url = legacyUrl,
            version = 2,
            lastModifiedAt = 20,
            history = listOf(
                history("/h1", lastRead = 1_000, duration = 60),
                history("/h2", lastRead = 0, duration = 99),
                history("/h3", lastRead = 500, duration = 20),
            ),
        )

        val merged = coalesceHitomiBackupMangas(listOf(stale, winner)).single()

        assertEquals(listOf("/h1", "/h2", "/h3"), merged.history.map { it.url })
        // A higher-authority tombstone must not be resurrected by the stale live read.
        assertEquals(0L, merged.history[0].lastRead)
        assertEquals(5L, merged.history[0].readDuration)
        // Tied tombstones keep the larger duration; a URL only the stale entry has is preserved.
        assertEquals(0L, merged.history[1].lastRead)
        assertEquals(7L, merged.history[1].readDuration)
        assertEquals(500L, merged.history[2].lastRead)
        assertEquals(20L, merged.history[2].readDuration)
    }

    @Test
    fun `later unfavorite wins while stale alias nonfavorite cannot unfavorite`() {
        val favorite = BackupManga(
            source = delegated,
            url = canonical,
            favorite = true,
            favoriteModifiedAt = 100L,
            dateAdded = 500,
        )
        val laterUnfavorite = BackupManga(
            source = HitomiIdentity.OLD_SOURCE_ID,
            url = legacyUrl,
            favorite = false,
            favoriteModifiedAt = 200L,
            dateAdded = 999,
        )
        val staleNonFavorite = BackupManga(
            source = HitomiIdentity.OLD_SOURCE_ID,
            url = legacyUrl,
            favorite = false,
            favoriteModifiedAt = 50L,
        )
        val missingTimestampNonFavorite = BackupManga(
            source = HitomiIdentity.OLD_SOURCE_ID,
            url = legacyUrl,
            favorite = false,
            favoriteModifiedAt = null,
        )

        val unfavorited = coalesceHitomiBackupMangas(listOf(favorite, laterUnfavorite)).single()
        assertFalse(unfavorited.favorite)
        assertEquals(200L, unfavorited.favoriteModifiedAt)

        val stillFavorite = coalesceHitomiBackupMangas(listOf(favorite, staleNonFavorite)).single()
        assertTrue(stillFavorite.favorite)
        assertEquals(100L, stillFavorite.favoriteModifiedAt)
        assertEquals(500L, stillFavorite.dateAdded)

        val stillFavoriteNullTime = coalesceHitomiBackupMangas(
            listOf(favorite, missingTimestampNonFavorite),
        ).single()
        assertTrue(stillFavoriteNullTime.favorite)
        assertEquals(100L, stillFavoriteNullTime.favoriteModifiedAt)
    }

    @Test
    fun `favorite timestamp tie preserves favorite and chooses the earliest meaningful dateAdded`() {
        val first = BackupManga(
            source = delegated,
            url = canonical,
            favorite = true,
            favoriteModifiedAt = 100L,
            dateAdded = 300,
        )
        val tiedUnfavorite = BackupManga(
            source = delegated,
            url = legacyUrl,
            favorite = false,
            favoriteModifiedAt = 100L,
            dateAdded = 0,
        )
        val olderFavorite = BackupManga(
            source = HitomiIdentity.OLD_SOURCE_ID,
            url = "/imageset/other-123.html",
            favorite = true,
            favoriteModifiedAt = 100L,
            dateAdded = 200,
        )
        val bothNullFavorite = BackupManga(
            source = delegated,
            url = canonical,
            favorite = true,
            favoriteModifiedAt = null,
            dateAdded = 0,
        )
        val bothNullUnfavorite = BackupManga(
            source = delegated,
            url = legacyUrl,
            favorite = false,
            favoriteModifiedAt = null,
        )

        val merged = coalesceHitomiBackupMangas(listOf(first, tiedUnfavorite, olderFavorite)).single()
        assertTrue(merged.favorite)
        assertEquals(100L, merged.favoriteModifiedAt)
        assertEquals(200L, merged.dateAdded)

        val mergedNullTie = coalesceHitomiBackupMangas(listOf(bothNullFavorite, bothNullUnfavorite)).single()
        assertTrue(mergedNullTie.favorite)
        assertEquals(null, mergedNullTie.favoriteModifiedAt)
    }

    @Test
    fun `winner is highest version then newest modification then canonical identity`() {
        val olderVersionNewerTime = BackupManga(
            source = delegated,
            url = canonical,
            title = "v4 newer time",
            version = 4,
            lastModifiedAt = 1_000,
            chapterFlags = 4,
        )
        val higherVersion = BackupManga(
            source = HitomiIdentity.OLD_SOURCE_ID,
            url = legacyUrl,
            title = "v5 legacy",
            version = 5,
            lastModifiedAt = 10,
            chapterFlags = 1,
        )
        val mergedV5 = coalesceHitomiBackupMangas(listOf(olderVersionNewerTime, higherVersion)).single()
        assertEquals("v5 legacy", mergedV5.title)
        assertEquals(1, mergedV5.chapterFlags)
        assertEquals(5L, mergedV5.version)
        assertEquals(10L, mergedV5.lastModifiedAt)

        val sameVersionOlder = BackupManga(
            source = delegated,
            url = canonical,
            title = "older time",
            version = 5,
            lastModifiedAt = 10,
            chapterFlags = 9,
        )
        val sameVersionNewer = BackupManga(
            source = delegated,
            url = legacyUrl,
            title = "newer time",
            version = 5,
            lastModifiedAt = 20,
            chapterFlags = 2,
        )
        val mergedTime = coalesceHitomiBackupMangas(listOf(sameVersionOlder, sameVersionNewer)).single()
        assertEquals("newer time", mergedTime.title)
        assertEquals(2, mergedTime.chapterFlags)
        assertEquals(20L, mergedTime.lastModifiedAt)

        val canonicalEntry = BackupManga(
            source = delegated,
            url = canonical,
            title = "canonical",
            version = 5,
            lastModifiedAt = 20,
        )
        val legacyEntry = BackupManga(
            source = delegated,
            url = legacyUrl,
            title = "legacy",
            version = 5,
            lastModifiedAt = 20,
        )
        val mergedCanonical = coalesceHitomiBackupMangas(listOf(legacyEntry, canonicalEntry)).single()
        assertEquals("canonical", mergedCanonical.title)

        val tiedA = BackupManga(
            source = delegated,
            url = canonical,
            title = "first",
            version = 5,
            lastModifiedAt = 20,
        )
        val tiedB = BackupManga(
            source = delegated,
            url = canonical,
            title = "second",
            version = 5,
            lastModifiedAt = 20,
        )
        assertEquals("first", coalesceHitomiBackupMangas(listOf(tiedA, tiedB)).single().title)
    }

    @Test
    fun `coalescing unions tracking excluded scanlators and merged entries without dropping disjoint data`() {
        val winnerSettings = BackupMergeSettings(
            chapterSortMode = 2,
            infoMangaUrl = "/info",
            infoMangaSourceId = 1L,
            copyReadState = true,
        )
        val winner = BackupManga(
            source = delegated,
            url = canonical,
            version = 5,
            lastModifiedAt = 100,
            tracking = listOf(BackupTracking(syncId = 1, score = 8F)),
            excludedScanlators = listOf("a"),
            mergedEntries = listOf(
                BackupMergedEntry(mangaSourceId = 1L, mangaUrl = "/x", chapterPriority = 1),
            ),
            mergeSettings = winnerSettings,
        )
        val stale = BackupManga(
            source = HitomiIdentity.OLD_SOURCE_ID,
            url = legacyUrl,
            version = 2,
            lastModifiedAt = 20,
            tracking = listOf(
                BackupTracking(syncId = 2, score = 5F),
                BackupTracking(syncId = 1, score = 1F),
            ),
            excludedScanlators = listOf("b", "a"),
            mergedEntries = listOf(
                BackupMergedEntry(mangaSourceId = 1L, mangaUrl = "/y", chapterPriority = 2),
                BackupMergedEntry(mangaSourceId = 1L, mangaUrl = "/x", chapterPriority = 9),
            ),
            mergeSettings = BackupMergeSettings(
                chapterSortMode = 9,
            ),
        )

        val merged = coalesceHitomiBackupMangas(listOf(stale, winner)).single()

        assertEquals(setOf(1, 2), merged.tracking.map { it.syncId }.toSet())
        assertEquals(8F, merged.tracking.single { it.syncId == 1 }.score)
        assertEquals(5F, merged.tracking.single { it.syncId == 2 }.score)
        assertEquals(listOf("b", "a"), merged.excludedScanlators)
        assertEquals(listOf("/y", "/x"), merged.mergedEntries.map { it.mangaUrl })
        assertEquals(1, merged.mergedEntries.single { it.mangaUrl == "/x" }.chapterPriority)
        assertEquals(2, merged.mergedEntries.single { it.mangaUrl == "/y" }.chapterPriority)
        assertEquals(winnerSettings, merged.mergeSettings)
    }

    @Test
    fun `complete chapter list coalescing keeps only the authoritative chapters`() {
        val winner = BackupManga(
            source = delegated,
            url = canonical,
            version = 5,
            lastModifiedAt = 100,
            chapters = listOf(chapter("/c1", version = 5, lastModifiedAt = 50)),
        )
        val stale = BackupManga(
            source = HitomiIdentity.OLD_SOURCE_ID,
            url = legacyUrl,
            version = 2,
            lastModifiedAt = 20,
            chapters = listOf(
                chapter("/c1", version = 1, lastModifiedAt = 10),
                chapter("/c2", version = 1, lastModifiedAt = 10),
            ),
        )

        val complete = coalesceHitomiBackupMangas(listOf(stale, winner), completeChapterList = true).single()
        assertEquals(listOf("/c1"), complete.chapters.map { it.url })

        // A non-complete restore still unions disjoint chapter data from both duplicates.
        val union = coalesceHitomiBackupMangas(listOf(stale, winner), completeChapterList = false).single()
        assertEquals(listOf("/c1", "/c2"), union.chapters.map { it.url })
    }

    @Test
    fun `merge settings fall back to a lower-authority duplicate when the winner carries none`() {
        val staleSettings = BackupMergeSettings(
            chapterSortMode = 9,
            infoMangaUrl = "/info",
            infoMangaSourceId = 1L,
            copyReadState = true,
        )
        val winner = BackupManga(
            source = delegated,
            url = canonical,
            version = 5,
            lastModifiedAt = 100,
        )
        val stale = BackupManga(
            source = HitomiIdentity.OLD_SOURCE_ID,
            url = legacyUrl,
            version = 2,
            lastModifiedAt = 20,
            mergeSettings = staleSettings,
        )

        assertEquals(
            staleSettings,
            coalesceHitomiBackupMangas(listOf(winner, stale)).single().mergeSettings,
        )

        // With settings nowhere the merged entry has none either.
        val staleWithoutSettings = BackupManga(
            source = HitomiIdentity.OLD_SOURCE_ID,
            url = legacyUrl,
            version = 2,
            lastModifiedAt = 20,
        )
        assertEquals(
            null,
            coalesceHitomiBackupMangas(listOf(winner, staleWithoutSettings)).single().mergeSettings,
        )
    }

    @Test
    fun `singleton hitomi entry with internal duplicates is folded into a new instance`() {
        fun entry(source: Long, url: String) = BackupManga(
            source = source,
            url = url,
            title = "Singles with duplicates",
            version = 5,
            lastModifiedAt = 100,
            favorite = true,
            dateAdded = 50,
            chapters = listOf(
                chapter("/c1", read = false, version = 1, lastModifiedAt = 10, name = "stale"),
                chapter(
                    "/c1",
                    read = true,
                    bookmark = true,
                    lastPageRead = 7,
                    version = 3,
                    lastModifiedAt = 30,
                    name = "winner",
                ),
            ),
            history = listOf(
                history("/h1", lastRead = 10, duration = 5),
                history("/h1", lastRead = 20, duration = 7),
            ),
            categories = listOf(1, 2, 1),
            mergedEntries = listOf(
                BackupMergedEntry(mangaSourceId = HitomiIdentity.OLD_SOURCE_ID, mangaUrl = legacyUrl),
                BackupMergedEntry(mangaSourceId = delegated, mangaUrl = canonical),
            ),
            tracking = listOf(
                BackupTracking(syncId = 1, score = 2F),
                BackupTracking(syncId = 1, score = 5F),
            ),
            excludedScanlators = listOf("a", "a", "b"),
        )

        val inputs = listOf(
            entry(delegated, canonical),
            entry(HitomiIdentity.OLD_SOURCE_ID, legacyUrl),
        )
        for (input in inputs) {
            val folded = coalesceHitomiBackupMangas(listOf(input)).single()

            assertNotSame(input, folded)
            assertEquals(delegated, folded.source)
            assertEquals(canonical, folded.url)
            assertEquals(listOf("/c1"), folded.chapters.map { it.url })
            val c1 = folded.chapters.single()
            assertTrue(c1.read)
            assertTrue(c1.bookmark)
            assertEquals(7L, c1.lastPageRead)
            assertEquals(3L, c1.version)
            assertEquals(30L, c1.lastModifiedAt)
            assertEquals("winner", c1.name)
            assertEquals(listOf("/h1"), folded.history.map { it.url })
            assertEquals(20L, folded.history.single().lastRead)
            assertEquals(7L, folded.history.single().readDuration)
            assertEquals(listOf(1L, 2L), folded.categories)
            assertEquals(1, folded.mergedEntries.size)
            assertEquals(1, folded.tracking.size)
            assertEquals(listOf("a", "b"), folded.excludedScanlators)
            // The singleton input and its child lists are untouched.
            assertEquals(2, input.chapters.size)
            assertEquals(2, input.history.size)
            assertEquals(listOf(1L, 2L, 1L), input.categories)
            assertEquals(2, input.mergedEntries.size)
            assertEquals(2, input.tracking.size)
            assertEquals(listOf("a", "a", "b"), input.excludedScanlators)
        }
    }

    @Test
    fun `hitomi identity fingerprints normalize aliases and distinguish distinct identities`() {
        val canonicalFingerprint = hitomiIdentityFingerprint(delegated, canonical)
        assertEquals(canonicalFingerprint, hitomiIdentityFingerprint(HitomiIdentity.OLD_SOURCE_ID, legacyUrl))
        assertEquals(
            canonicalFingerprint,
            hitomiIdentityFingerprint(delegated, "/doujinshi/another-123.html"),
        )
        assertTrue(
            canonicalFingerprint != hitomiIdentityFingerprint(
                delegated,
                "https://hitomi.la/galleries/456.html",
            ),
        )
        assertTrue(
            canonicalFingerprint != hitomiIdentityFingerprint(english, canonical),
        )
    }

    @Test
    fun `hitomi duplicate identity count matches the entries coalescing drops`() {
        val identities = listOf(
            delegated to canonical,
            HitomiIdentity.OLD_SOURCE_ID to legacyUrl,
            delegated to canonical,
            english to canonical,
            english to "/manga/other-slug-123.html",
            42L to "/same",
            42L to "/same",
        )

        assertEquals(3, countHitomiDuplicateIdentities(identities))

        val entries = listOf(
            BackupManga(source = delegated, url = canonical, version = 5, lastModifiedAt = 100),
            BackupManga(source = HitomiIdentity.OLD_SOURCE_ID, url = legacyUrl, version = 2, lastModifiedAt = 20),
            BackupManga(source = delegated, url = canonical, version = 5, lastModifiedAt = 100),
            BackupManga(source = english, url = canonical, version = 5, lastModifiedAt = 100),
            BackupManga(source = english, url = "/manga/other-slug-123.html", version = 5, lastModifiedAt = 100),
            BackupManga(source = 42L, url = "/same", version = 5, lastModifiedAt = 100),
            BackupManga(source = 42L, url = "/same", version = 5, lastModifiedAt = 100),
        )
        assertEquals(entries.size - 3, coalesceHitomiBackupMangas(entries).size)
    }
}
