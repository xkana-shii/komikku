// KUN -->
package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupFlatMetadata
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupMergeSettings
import eu.kanade.tachiyomi.data.backup.models.BackupMergedEntry
import eu.kanade.tachiyomi.data.backup.models.metadata.BackupSearchMetadata
import eu.kanade.tachiyomi.data.backup.models.metadata.BackupSearchTag
import eu.kanade.tachiyomi.data.backup.models.metadata.BackupSearchTitle
import eu.kanade.tachiyomi.source.online.all.Hitomi
import exh.metadata.metadata.syMetadata
import exh.metadata.metadata.withSyMetadata
import exh.source.HITOMI_OLD_ID
import exh.source.MERGED_SOURCE_ID
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import komikun.hitomi.HitomiIdentity
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mihon.core.common.extensions.toByteArray
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.backup.model.RestoredManga
import tachiyomi.domain.backup.repository.RestoreRepository
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.domain.manga.model.MergeSettings
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.service.SourceManager

class MangaRestorerTest {

    private val restoreRepository: RestoreRepository = mockk(relaxed = true)
    private val getCategories: GetCategories = mockk()
    private val fetchInterval: FetchInterval = mockk(relaxed = true)
    private val sourceManager: SourceManager = mockk {
        coEvery { getOrStub(any()) } returns StubSource(1L, "en", "Source")
    }

    private fun createRestorer(isSync: Boolean = true): MangaRestorer {
        val restorer = MangaRestorer(
            restoreRepository = restoreRepository,
            getCategories = getCategories,
            fetchInterval = fetchInterval,
            sourceManager = sourceManager,
            syncPreferences = SyncPreferences(InMemoryPreferenceStore()),
        )
        restorer.isSync = isSync
        return restorer
    }

    @Test
    fun `restore resolves categories by backup category and db name when restoreCategories is true`() = runTest {
        val restorer = createRestorer(isSync = true)
        val dbCategories = listOf(
            Category(id = 10L, name = "Reading", order = 0, flags = 0, hidden = false, uid = 100L),
            Category(id = 20L, name = "Completed", order = 1, flags = 0, hidden = false, uid = 200L),
        )
        coEvery { getCategories.await() } returns dbCategories

        val backupCategories = listOf(
            BackupCategory(name = "Reading", order = 0, uid = 100L),
            BackupCategory(name = "Completed", order = 1, uid = 200L),
        )
        val backupManga = BackupManga(
            url = "/test/1",
            title = "Test Manga",
            categories = listOf(0L, 1L),
        )

        val entriesSlot = slot<List<RestoredManga>>()
        coEvery {
            restoreRepository.restoreManga(
                capture(entriesSlot),
                isSync = true,
                restoreCategories = true,
                update = any(),
            )
        } returns Unit

        restorer.restore(
            backupMangas = listOf(backupManga),
            backupCategories = backupCategories,
            restoreCategories = true,
        )

        val captured = entriesSlot.captured.single()
        assertEquals(listOf(10L, 20L), captured.categoryIds)
    }

    @Test
    fun `restore forwards replaces categories only for an answer that lists none`() = runTest {
        val restorer = createRestorer(isSync = true)
        coEvery { getCategories.await() } returns emptyList()
        val entriesSlot = slot<List<RestoredManga>>()
        coEvery {
            restoreRepository.restoreManga(
                capture(entriesSlot),
                isSync = true,
                restoreCategories = true,
                update = any(),
            )
        } returns Unit

        val empty = BackupManga(url = "/test/1", title = "Test Manga", categories = emptyList())
        restorer.restore(
            backupMangas = listOf(empty),
            backupCategories = emptyList(),
            replacesCategories = true,
        )
        assertEquals(true, entriesSlot.captured.single().replacesCategories)

        restorer.restore(
            backupMangas = listOf(empty),
            backupCategories = emptyList(),
            replacesCategories = false,
        )
        assertEquals(false, entriesSlot.captured.single().replacesCategories)

        val withCategory = BackupManga(url = "/test/2", title = "Test Manga", categories = listOf(0L))
        restorer.restore(
            backupMangas = listOf(withCategory),
            backupCategories = emptyList(),
            replacesCategories = true,
        )
        // An answer that names a category must never be taken to say the manga has none.
        assertEquals(false, entriesSlot.captured.single().replacesCategories)
    }

    @Test
    fun `restore forwards the chapter pruning snapshot to the repository`() = runTest {
        val restorer = createRestorer(isSync = true)
        restorer.removeMissingChaptersBefore = 1_000L
        coEvery { getCategories.await() } returns emptyList()

        coEvery {
            restoreRepository.restoreManga(
                any(),
                isSync = true,
                restoreCategories = true,
                removeMissingChaptersBefore = 1_000L,
                update = any(),
            )
        } returns Unit

        restorer.restore(
            backupMangas = listOf(BackupManga(url = "/test/1", title = "Test Manga")),
            backupCategories = emptyList(),
        )

        coVerify(exactly = 1) {
            restoreRepository.restoreManga(
                any(),
                isSync = true,
                restoreCategories = true,
                removeMissingChaptersBefore = 1_000L,
                update = any(),
            )
        }
    }

    @Test
    fun `restore leaves categoryIds empty and passes restoreCategories false when disabled`() = runTest {
        val restorer = createRestorer(isSync = true)
        val dbCategories = listOf(
            Category(id = 10L, name = "Reading", order = 0, flags = 0, hidden = false, uid = 100L),
        )
        coEvery { getCategories.await() } returns dbCategories

        val backupManga = BackupManga(
            url = "/test/1",
            title = "Test Manga",
            categories = listOf(0L),
        )

        val entriesSlot = slot<List<RestoredManga>>()
        coEvery {
            restoreRepository.restoreManga(
                capture(entriesSlot),
                isSync = true,
                restoreCategories = false,
                update = any(),
            )
        } returns Unit

        restorer.restore(
            backupMangas = listOf(backupManga),
            backupCategories = emptyList(),
            restoreCategories = false,
        )

        val captured = entriesSlot.captured.single()
        assertEquals(emptyList<Long>(), captured.categoryIds)
        coVerify(exactly = 1) {
            restoreRepository.restoreManga(
                any(),
                isSync = true,
                restoreCategories = false,
                update = any(),
            )
        }
    }

    @Test
    fun `restore falls back to local category order when backup categories map is missing entry`() = runTest {
        val restorer = createRestorer(isSync = true)
        val dbCategories = listOf(
            Category(id = 42L, name = "Local Only", order = 2, flags = 0, hidden = false, uid = 300L),
        )
        coEvery { getCategories.await() } returns dbCategories

        val backupManga = BackupManga(
            url = "/test/1",
            title = "Test Manga",
            categories = listOf(2L),
        )

        val entriesSlot = slot<List<RestoredManga>>()
        coEvery {
            restoreRepository.restoreManga(
                capture(entriesSlot),
                isSync = true,
                restoreCategories = true,
                update = any(),
            )
        } returns Unit

        restorer.restore(
            backupMangas = listOf(backupManga),
            backupCategories = emptyList(), // e.g. empty or delta missing this category
            restoreCategories = true,
        )

        val captured = entriesSlot.captured.single()
        assertEquals(listOf(42L), captured.categoryIds)
    }

    @Test
    fun `restore preserves categories when incoming category orders cannot be matched in sync`() = runTest {
        val restorer = createRestorer(isSync = true)
        val dbCategories = listOf(
            Category(id = 42L, name = "Local Only", order = 2, flags = 0, hidden = false, uid = 300L),
        )
        coEvery { getCategories.await() } returns dbCategories

        // Incoming category order 99 does not exist in dbCategories or backupCategories
        val backupManga = BackupManga(
            url = "/test/1",
            title = "Test Manga",
            categories = listOf(99L),
        )

        val entriesSlot = slot<List<RestoredManga>>()
        coEvery {
            restoreRepository.restoreManga(
                capture(entriesSlot),
                isSync = true,
                restoreCategories = true,
                update = any(),
            )
        } returns Unit

        restorer.restore(
            backupMangas = listOf(backupManga),
            backupCategories = emptyList(),
            restoreCategories = true,
        )

        val captured = entriesSlot.captured.single()
        assertEquals(null, captured.categoryIds)
    }

    @Test
    fun `restore resolves categories by normalized name when case differs or orders shifted`() = runTest {
        val restorer = createRestorer(isSync = true)
        val dbCategories = listOf(
            Category(id = 15L, name = "Action", order = 5, flags = 0, hidden = false, uid = 999L),
        )
        coEvery { getCategories.await() } returns dbCategories

        // Remote backup category has order 0 and different case, but same name
        val backupCategories = listOf(
            BackupCategory(name = "action", order = 0, uid = 888L),
        )
        val backupManga = BackupManga(
            url = "/test/1",
            title = "Test Manga",
            categories = listOf(0L),
        )

        val entriesSlot = slot<List<RestoredManga>>()
        coEvery {
            restoreRepository.restoreManga(
                capture(entriesSlot),
                isSync = true,
                restoreCategories = true,
                update = any(),
            )
        } returns Unit

        restorer.restore(
            backupMangas = listOf(backupManga),
            backupCategories = backupCategories,
            restoreCategories = true,
        )

        val captured = entriesSlot.captured.single()
        assertEquals(listOf(15L), captured.categoryIds)
    }

    @Test
    fun `restore forwards a marked empty custom info section as an explicit clear`() = runTest {
        val restorer = createRestorer(isSync = true)
        coEvery { getCategories.await() } returns emptyList()

        val entriesSlot = slot<List<RestoredManga>>()
        coEvery {
            restoreRepository.restoreManga(
                capture(entriesSlot),
                isSync = true,
                restoreCategories = true,
                update = any(),
            )
        } returns Unit

        restorer.restore(
            backupMangas = listOf(
                BackupManga(url = "/test/1", title = "Test Manga", customInfoIncluded = true),
            ),
            backupCategories = emptyList(),
        )

        val captured = entriesSlot.captured.single()
        assertEquals(true, captured.customInfoIncluded)
        // An empty section carries no overrides of its own; the marker is what tells the repository
        // this is an explicit clear rather than an unknown section.
        assertEquals(null, captured.manga.userTitle)
        assertEquals(null, captured.manga.userStatus)
        assertEquals("Test Manga", captured.manga.ogTitle)
    }

    @Test
    fun `restore keeps an unmarked custom info section as unknown`() = runTest {
        val restorer = createRestorer(isSync = true)
        coEvery { getCategories.await() } returns emptyList()

        val entriesSlot = slot<List<RestoredManga>>()
        coEvery {
            restoreRepository.restoreManga(
                capture(entriesSlot),
                isSync = true,
                restoreCategories = true,
                update = any(),
            )
        } returns Unit

        restorer.restore(
            backupMangas = listOf(BackupManga(url = "/test/1", title = "Test Manga")),
            backupCategories = emptyList(),
        )

        val captured = entriesSlot.captured.single()
        assertEquals(null, captured.customInfoIncluded)
        assertEquals(null, captured.manga.userTitle)
    }

    @Test
    fun `restore carries the backup custom overrides onto the manga`() = runTest {
        val restorer = createRestorer(isSync = true)
        coEvery { getCategories.await() } returns emptyList()

        val entriesSlot = slot<List<RestoredManga>>()
        coEvery {
            restoreRepository.restoreManga(
                capture(entriesSlot),
                isSync = true,
                restoreCategories = true,
                update = any(),
            )
        } returns Unit

        restorer.restore(
            backupMangas = listOf(
                BackupManga(
                    url = "/test/1",
                    title = "Test Manga",
                    customTitle = "Edited",
                    customAuthor = "Edited author",
                    customThumbnailUrl = "https://edited.example/cover.jpg",
                    customGenre = listOf("Action"),
                    customStatus = 2,
                    altTitles = listOf("Source other title"),
                    score = 60,
                    customAltTitles = listOf("Other"),
                    customScore = 87,
                    customInfoIncluded = true,
                ),
            ),
            backupCategories = emptyList(),
        )

        val manga = entriesSlot.captured.single().manga
        // The overrides ride on the manga itself; the remote fields keep the source's values.
        assertEquals("Edited", manga.userTitle)
        assertEquals("Edited author", manga.userAuthor)
        assertEquals("https://edited.example/cover.jpg", manga.userThumbnailUrl)
        assertEquals(listOf("Action"), manga.userGenre)
        assertEquals(2L, manga.userStatus)
        assertEquals(listOf("Other"), manga.altTitles)
        assertEquals(listOf("Source other title"), manga.ogAltTitles)
        assertEquals(87, manga.rating?.score)
        assertEquals(60, manga.ogRating?.score)
        assertEquals("Test Manga", manga.ogTitle)
        assertEquals("Edited", manga.title)
    }

    @Test
    fun `restore forwards the merged reference marker`() = runTest {
        val restorer = createRestorer(isSync = true)
        coEvery { getCategories.await() } returns emptyList()

        val entriesSlot = slot<List<RestoredManga>>()
        coEvery {
            restoreRepository.restoreManga(
                capture(entriesSlot),
                isSync = true,
                restoreCategories = true,
                update = any(),
            )
        } returns Unit

        restorer.restore(
            backupMangas = listOf(
                BackupManga(url = "/merge", title = "Merged", mergedMangaReferencesIncluded = true),
            ),
            backupCategories = emptyList(),
        )

        assertEquals(true, entriesSlot.captured.single().mergedMangaReferencesIncluded)
    }

    @Test
    fun `restore keeps an unmarked merged reference section as unknown`() = runTest {
        val restorer = createRestorer(isSync = true)
        coEvery { getCategories.await() } returns emptyList()

        val entriesSlot = slot<List<RestoredManga>>()
        coEvery {
            restoreRepository.restoreManga(
                capture(entriesSlot),
                isSync = true,
                restoreCategories = true,
                update = any(),
            )
        } returns Unit

        restorer.restore(
            backupMangas = listOf(BackupManga(url = "/merge", title = "Merged")),
            backupCategories = emptyList(),
        )

        assertEquals(null, entriesSlot.captured.single().mergedMangaReferencesIncluded)
    }

    /**
     * A pre-split payload stores the merge-level settings on a `manga_source = 6969` self-reference
     * row, which the creator appends last. The children's own `chapterSortMode` is always 0, so
     * taking the first row silently reset every restored merge to "no dedupe".
     */
    @Test
    fun `a pre-split payload takes the sort mode from its self-reference, not the first child`() = runTest {
        val restorer = createRestorer(isSync = false)
        coEvery { getCategories.await() } returns emptyList()

        val entriesSlot = slot<List<RestoredManga>>()
        coEvery {
            restoreRepository.restoreManga(
                capture(entriesSlot),
                isSync = false,
                restoreCategories = true,
                update = any(),
            )
        } returns Unit

        restorer.restore(
            backupMangas = listOf(preSplitMerge()),
            backupCategories = emptyList(),
        )

        val settings = entriesSlot.captured.single().mergeSettings!!
        assertEquals(MergeSettings.CHAPTER_SORT_PRIORITY, settings.chapterSortMode)
        // The info flag stays on the child row that carries it, as before the split.
        assertEquals("/child/b", settings.infoMangaUrl)
        assertEquals(SOURCE, settings.infoMangaSourceId)
    }

    /**
     * The same self-reference is not a child of the merge: storing it made the merge list itself,
     * let it pick itself as its info entry, and 61.sqm drops exactly that shape.
     */
    @Test
    fun `a pre-split self-reference is not restored as a child entry`() = runTest {
        val restorer = createRestorer(isSync = false)
        coEvery { getCategories.await() } returns emptyList()

        val entriesSlot = slot<List<RestoredManga>>()
        coEvery {
            restoreRepository.restoreManga(
                capture(entriesSlot),
                isSync = false,
                restoreCategories = true,
                update = any(),
            )
        } returns Unit

        restorer.restore(
            backupMangas = listOf(preSplitMerge()),
            backupCategories = emptyList(),
        )

        val restored = entriesSlot.captured.single()
        assertEquals(listOf("/child/a", "/child/b"), restored.mergedEntries.map { it.mangaUrl })
        assertEquals(listOf(SOURCE, SOURCE), restored.mergedEntries.map { it.mangaSourceId })
    }

    @Test
    fun `hitomi merge references and settings restore canonical urls and the delegated source`() = runTest {
        val restorer = createRestorer(isSync = false)
        coEvery { getCategories.await() } returns emptyList()

        val entriesSlot = slot<List<RestoredManga>>()
        coEvery {
            restoreRepository.restoreManga(
                capture(entriesSlot),
                isSync = false,
                restoreCategories = true,
                update = any(),
            )
        } returns Unit

        val delegated = Hitomi.HITOMI_SOURCE_IDS.first()
        restorer.restore(
            backupMangas = listOf(
                BackupManga(
                    url = "/merge/hitomi",
                    title = "Hitomi merge",
                    mergedEntries = listOf(
                        BackupMergedEntry(
                            mangaUrl = "/manga/some-slug-123.html",
                            mangaSourceId = HITOMI_OLD_ID,
                            chapterPriority = 1,
                            isInfoManga = true,
                        ),
                    ),
                ),
                BackupManga(
                    url = "/merge/hitomi-settings",
                    title = "Hitomi merge settings",
                    mergeSettings = BackupMergeSettings(
                        chapterSortMode = MergeSettings.CHAPTER_SORT_PRIORITY,
                        infoMangaUrl = "/manga/legacy-slug-456.html",
                        infoMangaSourceId = HITOMI_OLD_ID,
                    ),
                ),
            ),
            backupCategories = emptyList(),
        )

        val restored = entriesSlot.captured
        val ref = restored[0].mergedEntries.single()
        assertEquals("https://hitomi.la/galleries/123.html", ref.mangaUrl)
        assertEquals(delegated, ref.mangaSourceId)
        val settings = restored[0].mergeSettings!!
        assertEquals("https://hitomi.la/galleries/123.html", settings.infoMangaUrl)
        assertEquals(delegated, settings.infoMangaSourceId)

        val newSettings = restored[1].mergeSettings!!
        assertEquals("https://hitomi.la/galleries/456.html", newSettings.infoMangaUrl)
        assertEquals(delegated, newSettings.infoMangaSourceId)
    }

    @Test
    fun `existing matcher canonicalizes legacy hitomi backup and local urls`() = runTest {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"

        // Canonical local rows in the map, legacy backup URLs of every gallery path form.
        coEvery { restoreRepository.getMangaUrlsBySourceId() } returns mapOf(
            delegated to setOf(canonical),
        )
        val canonicalLocal = createRestorer().getExistingMatcher()
        assertTrue(canonicalLocal(BackupManga(source = delegated, url = "/doujinshi/slug-123.html", title = "x")))
        assertTrue(canonicalLocal(BackupManga(source = delegated, url = "/imageset/slug-123.html", title = "x")))
        assertTrue(canonicalLocal(BackupManga(source = delegated, url = "/manga/slug-123.html", title = "x")))
        assertTrue(
            canonicalLocal(
                BackupManga(source = HITOMI_OLD_ID, url = "/doujinshi/slug-123.html", title = "x"),
            ),
        )
        assertFalse(canonicalLocal(BackupManga(source = delegated, url = "/doujinshi/slug-999.html", title = "x")))
        // Another Hitomi language source id is a different source, not the same entry.
        val anotherLanguage = HitomiIdentity.SOURCE_IDS[1]
        assertFalse(canonicalLocal(BackupManga(source = anotherLanguage, url = canonical, title = "x")))

        // Legacy local rows (legacy gallery URL and the old in-app source id), canonical backup URL.
        coEvery { restoreRepository.getMangaUrlsBySourceId() } returns mapOf(
            delegated to setOf("https://hitomi.la/doujinshi/slug-123.html"),
            HITOMI_OLD_ID to setOf("https://hitomi.la/manga/slug-123.html"),
        )
        val legacyLocal = createRestorer().getExistingMatcher()
        assertTrue(legacyLocal(BackupManga(source = delegated, url = canonical, title = "x")))
        assertTrue(legacyLocal(BackupManga(source = HITOMI_OLD_ID, url = canonical, title = "x")))

        // The old in-app id maps only to the first delegated source: a legacy 6910 local row is
        // not the same entry as an English backup, and an English local row is not the first source.
        val canonicalOld = "https://hitomi.la/galleries/124.html"
        coEvery { restoreRepository.getMangaUrlsBySourceId() } returns mapOf(
            HITOMI_OLD_ID to setOf("https://hitomi.la/manga/legacy-slug-124.html"),
        )
        val oldOnlyLocal = createRestorer().getExistingMatcher()
        assertTrue(oldOnlyLocal(BackupManga(source = HITOMI_OLD_ID, url = canonicalOld, title = "x")))
        assertTrue(oldOnlyLocal(BackupManga(source = delegated, url = canonicalOld, title = "x")))
        assertFalse(oldOnlyLocal(BackupManga(source = HitomiIdentity.SOURCE_IDS[1], url = canonicalOld, title = "x")))

        val canonicalEnglish = "https://hitomi.la/galleries/125.html"
        coEvery { restoreRepository.getMangaUrlsBySourceId() } returns mapOf(
            HitomiIdentity.SOURCE_IDS[1] to setOf(canonicalEnglish),
        )
        val englishOnlyLocal = createRestorer().getExistingMatcher()
        assertTrue(englishOnlyLocal(BackupManga(source = HitomiIdentity.SOURCE_IDS[1], url = canonicalEnglish, title = "x")))
        assertFalse(englishOnlyLocal(BackupManga(source = delegated, url = canonicalEnglish, title = "x")))
        assertFalse(englishOnlyLocal(BackupManga(source = HITOMI_OLD_ID, url = canonicalEnglish, title = "x")))

        // Non-Hitomi matching stays exact.
        coEvery { restoreRepository.getMangaUrlsBySourceId() } returns mapOf(10L to setOf("/m"))
        val nonHitomi = createRestorer().getExistingMatcher()
        assertTrue(nonHitomi(BackupManga(source = 10L, url = "/m", title = "x")))
        assertFalse(nonHitomi(BackupManga(source = 10L, url = "/manga/slug-123.html", title = "x")))
    }

    private fun preSplitMerge() = BackupManga(
        url = "/merge",
        title = "Merged",
        mergedEntries = listOf(
            BackupMergedEntry(mangaUrl = "/child/a", mangaSourceId = SOURCE, chapterPriority = 1),
            BackupMergedEntry(
                mangaUrl = "/child/b",
                mangaSourceId = SOURCE,
                chapterPriority = 2,
                isInfoManga = true,
            ),
            // The merge's own row: the only one carrying the merge-level sort mode.
            BackupMergedEntry(
                mangaUrl = "/merge",
                mangaSourceId = MERGED_SOURCE_ID,
                chapterSortMode = MergeSettings.CHAPTER_SORT_PRIORITY,
            ),
        ),
    )

    @Test
    fun `Category nameToUid generates deterministic positive 63-bit UIDs`() {
        val uid1 = Category.nameToUid("Action")
        val uid2 = Category.nameToUid("action ")
        val uid3 = Category.nameToUid("ACTION")

        assertEquals(uid1, uid2)
        assertEquals(uid1, uid3)
        org.junit.jupiter.api.Assertions.assertTrue(uid1 > 0L)
    }

    /**
     * A backup written before metadata moved into the memo carries it in field 601; the restorer no
     * longer folds that section into `manga.memo` — it carries the inner object on the entry, so the
     * repository folds it at the point where it knows the local row and can keep local metadata
     * winning over it.
     */
    @Test
    fun `restore carries a legacy flat metadata section for the repository to fold`() = runTest {
        val restorer = createRestorer(isSync = true)
        coEvery { getCategories.await() } returns emptyList()

        val entriesSlot = slot<List<RestoredManga>>()
        coEvery {
            restoreRepository.restoreManga(
                capture(entriesSlot),
                isSync = true,
                restoreCategories = true,
                update = any(),
            )
        } returns Unit

        val flat = legacyFlatMetadata()
        restorer.restore(
            backupMangas = listOf(BackupManga(url = "/test/1", title = "Test Manga", flatMetadata = flat)),
            backupCategories = emptyList(),
        )

        val entry = entriesSlot.captured.single()
        assertEquals(flat.toMemoMetadata(), entry.legacyFlatMetadata)
        // The empty memo is left for the repository: the restorer does not fold the 601 section in.
        assertEquals(null, entry.manga.memo.syMetadata())
    }

    /**
     * The memo is the metadata's new home: a payload that already carries it there (a current backup
     * that also kept the legacy section for older peers) must not have it replaced by the stale copy.
     * The restorer carries both untouched; the repository keeps the memo over the 601 section.
     */
    @Test
    fun `restore does not fold a legacy flat section over the memo metadata`() = runTest {
        val restorer = createRestorer(isSync = true)
        coEvery { getCategories.await() } returns emptyList()

        val entriesSlot = slot<List<RestoredManga>>()
        coEvery {
            restoreRepository.restoreManga(
                capture(entriesSlot),
                isSync = true,
                restoreCategories = true,
                update = any(),
            )
        } returns Unit

        val memo = JsonObject(mapOf("other" to JsonPrimitive("kept")))
            .withSyMetadata(buildJsonObject { put("gId", "from-memo") })
        restorer.restore(
            backupMangas = listOf(
                BackupManga(
                    url = "/test/1",
                    title = "Test Manga",
                    flatMetadata = legacyFlatMetadata(),
                    memo = memo.toByteArray(),
                ),
            ),
            backupCategories = emptyList(),
        )

        val entry = entriesSlot.captured.single()
        assertEquals(legacyFlatMetadata().toMemoMetadata(), entry.legacyFlatMetadata)
        val restoredMemo = entry.manga.memo
        assertEquals(JsonPrimitive("from-memo"), restoredMemo.syMetadata()?.json?.get("gId"))
        assertEquals(JsonPrimitive("kept"), restoredMemo["other"])
    }

    private fun legacyFlatMetadata() = BackupFlatMetadata(
        searchMetadata = BackupSearchMetadata(
            uploader = "u",
            extra = """{"gToken":"tok"}""",
            extraVersion = 3,
            indexedExtra = "from-flat",
        ),
        searchTags = listOf(BackupSearchTag(namespace = "artist", name = "art", type = 0)),
        searchTitles = listOf(BackupSearchTitle(title = "Title", type = 0)),
    )

    private companion object {
        const val SOURCE = 10L
    }
}
// KUN <--
