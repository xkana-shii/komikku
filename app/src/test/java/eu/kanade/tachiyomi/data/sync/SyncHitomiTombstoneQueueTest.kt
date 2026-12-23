package eu.kanade.tachiyomi.data.sync

import eu.kanade.domain.sync.SyncPreferences
import io.kotest.matchers.shouldBe
import komikun.hitomi.HitomiIdentity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga

/**
 * The pending tombstone queues treat keys as opaque: nothing is normalized on read, an
 * acknowledgement is exact, and only a new local deletion materializes a legacy Hitomi row's
 * canonical alias alongside its raw key. Cancellation of a live local row removes both aliases so
 * no stale alias can tombstone something that was re-added.
 */
class SyncHitomiTombstoneQueueTest {

    private val delegated = HitomiIdentity.SOURCE_IDS.first()
    private val canonical123 = "https://hitomi.la/galleries/123.html"
    private val canonical456 = "https://hitomi.la/galleries/456.html"
    private val legacyManga123 = "${HitomiIdentity.OLD_SOURCE_ID}|/doujinshi/slug-123.html"
    private val legacyManga456 = "${HitomiIdentity.OLD_SOURCE_ID}|/manga/legacy-456.html"
    private val canonicalManga123 = "$delegated|$canonical123"
    private val legacyChapter = "$legacyManga123\u001f/m/ch1"
    private val canonicalChapter = "$canonicalManga123\u001f/m/ch1"
    private val nonHitomiChapter = "1|/m\u001f/m/ch1"

    private fun syncPreferences(
        chapterKeys: Set<String> = emptySet(),
        mangaKeys: Set<String> = emptySet(),
    ) = SyncPreferences(
        InMemoryPreferenceStore(
            sequenceOf(
                InMemoryPreference("sync_service", 1, 0),
                InMemoryPreference("__APP_STATE_sync_server_supports_v2", true, false),
                InMemoryPreference("__APP_STATE_sync_v2_probed_host", "https://sync.tachiyomi.org", ""),
                InMemoryPreference("sync_library_entries", true, true),
                InMemoryPreference("__APP_STATE_sync_pending_deleted_chapter_keys", chapterKeys, emptySet<String>()),
                InMemoryPreference("__APP_STATE_sync_pending_deleted_manga_keys", mangaKeys, emptySet<String>()),
            ),
        ),
    )

    @Test
    fun `reading the chapter queue does not normalize or rewrite stored keys`() {
        val timedLegacy = "@1700000000|$legacyChapter"
        val prefs = syncPreferences(chapterKeys = setOf(legacyChapter, timedLegacy, "garbage"))
        val stored = prefs.pendingDeletedChapterKeys.get()

        assertEquals(setOf(legacyChapter, "garbage"), prefs.pendingDeletedChapters())
        assertEquals(
            setOf(
                PendingChapterDeletion(legacyChapter, null),
                PendingChapterDeletion(legacyChapter, 1_700_000_000),
            ),
            prefs.pendingChapterDeletions().toSet(),
        )
        // Reading must leave the stored queue byte for byte as it was, legacy forms included.
        assertEquals(stored, prefs.pendingDeletedChapterKeys.get())
    }

    @Test
    fun `a canonical chapter acknowledgement does not remove a raw legacy entry`() {
        val prefs = syncPreferences(chapterKeys = setOf(legacyChapter, nonHitomiChapter))

        prefs.forgetDeletedChapters(listOf(canonicalChapter))
        assertEquals(setOf(legacyChapter, nonHitomiChapter), prefs.pendingDeletedChapterKeys.get())

        // Only the exact raw key removes it.
        prefs.forgetDeletedChapters(listOf(legacyChapter))
        assertEquals(setOf(nonHitomiChapter), prefs.pendingDeletedChapterKeys.get())
    }

    @Test
    fun `remembering a legacy chapter deletion queues both raw and canonical aliases with the same time`() {
        val prefs = syncPreferences()

        prefs.rememberDeletedChapters(listOf(PendingChapterDeletion(legacyChapter, 500)))

        assertEquals(
            setOf("@500|$legacyChapter", "@500|$canonicalChapter"),
            prefs.pendingDeletedChapterKeys.get(),
        )
        assertEquals(
            setOf(
                PendingChapterDeletion(legacyChapter, 500),
                PendingChapterDeletion(canonicalChapter, 500),
            ),
            prefs.pendingChapterDeletions().toSet(),
        )
    }

    @Test
    fun `remembering a canonical chapter row queues only its own key`() {
        val prefs = syncPreferences()

        prefs.rememberDeletedChapters(listOf(PendingChapterDeletion(canonicalChapter, 500)))

        assertEquals(setOf("@500|$canonicalChapter"), prefs.pendingDeletedChapterKeys.get())
    }

    @Test
    fun `the untimed chapter entry point still expands a legacy deletion alias`() {
        val prefs = syncPreferences()

        prefs.rememberDeletedChapters(listOf(legacyChapter))

        assertEquals(setOf(legacyChapter, canonicalChapter), prefs.pendingDeletedChapterKeys.get())
    }

    @Test
    fun `cancelling a re-added chapter removes both raw and canonical pending aliases`() {
        val prefs = syncPreferences()
        prefs.rememberDeletedChapters(listOf(PendingChapterDeletion(legacyChapter, 500)))

        prefs.cancelDeletedChapters(listOf(legacyChapter))

        assertTrue(prefs.pendingDeletedChapterKeys.get().isEmpty())
    }

    @Test
    fun `cancelling a chapter by its canonical key also removes the legacy alias`() {
        val prefs = syncPreferences()
        prefs.rememberDeletedChapters(listOf(PendingChapterDeletion(legacyChapter, 500)))

        prefs.cancelDeletedChapters(listOf(canonicalChapter))

        assertTrue(prefs.pendingDeletedChapterKeys.get().isEmpty())
    }

    @Test
    fun `reading the manga queue does not normalize or rewrite stored keys`() {
        val timedRaw = "@1700000000|$legacyManga123"
        val prefs = syncPreferences(mangaKeys = setOf(timedRaw, legacyManga456, "garbage"))
        val stored = prefs.pendingDeletedMangaKeys.get()

        assertEquals(
            setOf(
                PendingMangaDeletion(legacyManga123, 1_700_000_000),
                PendingMangaDeletion(legacyManga456, null),
            ),
            prefs.pendingMangaDeletions().toSet(),
        )
        assertEquals(stored, prefs.pendingDeletedMangaKeys.get())
    }

    @Test
    fun `manga acknowledgements are exact and leave canonical or legacy aliases alone`() {
        val timedRaw = "@1700000000|$legacyManga123"
        val prefs = syncPreferences(mangaKeys = setOf(timedRaw, legacyManga456))

        // A canonical key that was never queued acknowledges nothing.
        prefs.forgetDeletedManga(listOf(canonicalManga123))
        assertEquals(setOf(timedRaw, legacyManga456), prefs.pendingDeletedMangaKeys.get())

        // The exact raw key removes only its own entry.
        prefs.forgetDeletedManga(listOf(legacyManga123))
        assertEquals(setOf(legacyManga456), prefs.pendingDeletedMangaKeys.get())
    }

    @Test
    fun `remembering a legacy hitomi manga deletion queues both keys with the same time`() {
        val prefs = syncPreferences()

        prefs.rememberDeletedManga(listOf(PendingMangaDeletion(legacyManga123, 500)))

        assertEquals(
            setOf("@500|$legacyManga123", "@500|$canonicalManga123"),
            prefs.pendingDeletedMangaKeys.get(),
        )
        assertEquals(
            setOf(
                PendingMangaDeletion(legacyManga123, 500),
                PendingMangaDeletion(canonicalManga123, 500),
            ),
            prefs.pendingMangaDeletions().toSet(),
        )
    }

    @Test
    fun `a canonical hitomi manga deletion queues only the canonical key`() {
        val prefs = syncPreferences()

        prefs.rememberDeletedManga(listOf(PendingMangaDeletion(canonicalManga123, 500)))

        assertEquals(setOf("@500|$canonicalManga123"), prefs.pendingDeletedMangaKeys.get())
    }

    @Test
    fun `cancelling a re-added legacy manga removes both raw and canonical aliases`() {
        val prefs = syncPreferences()
        prefs.rememberDeletedManga(listOf(PendingMangaDeletion(legacyManga123, 500)))

        prefs.cancelDeletedManga(listOf(legacyManga123))

        assertTrue(prefs.pendingDeletedMangaKeys.get().isEmpty())
    }

    @Test
    fun `cancelling a manga by its canonical key also removes the legacy alias`() {
        val prefs = syncPreferences()
        prefs.rememberDeletedManga(listOf(PendingMangaDeletion(legacyManga123, 500)))

        prefs.cancelDeletedManga(listOf(canonicalManga123))

        assertTrue(prefs.pendingDeletedMangaKeys.get().isEmpty())
    }

    @Test
    fun `live manga rows cancel their raw and canonical queued tombstones and keep deleted ones`() {
        val liveRawTombstone = "@500|1|/live"
        val liveCanonicalTombstone = "@500|$delegated|$canonical456"
        val deletedTombstone = "@500|2|/deleted"
        val prefs = syncPreferences(
            mangaKeys = setOf(
                "@500|$legacyManga123",
                "@500|$canonicalManga123",
                liveRawTombstone,
                liveCanonicalTombstone,
                deletedTombstone,
                "garbage",
            ),
        )
        val liveManga = listOf(
            Manga.create().copy(
                id = 1L,
                source = HitomiIdentity.OLD_SOURCE_ID,
                url = "/doujinshi/slug-123.html",
                lastModifiedAt = 800L,
            ),
            Manga.create().copy(id = 2L, source = 1L, url = "/live", lastModifiedAt = 800L),
            Manga.create().copy(id = 3L, source = delegated, url = canonical456, lastModifiedAt = 800L),
        )
        val liveRows = liveMangaTombstoneRows(liveManga)
        assertEquals(
            setOf(legacyManga123, "1|/live", "$delegated|$canonical456"),
            liveRows.map { it.key }.toSet(),
        )
        assertEquals(setOf(800L), liveRows.map { it.lastModifiedAt }.toSet())

        prefs.cancelDeletedMangaForNewerRows(liveRows)

        // Both Hitomi alias forms and the live non-Hitomi row are cancelled because the live row is
        // newer; deleted rows and the unreadable entry stay queued.
        assertEquals(setOf(deletedTombstone, "garbage"), prefs.pendingDeletedMangaKeys.get())
    }

    @Test
    fun `a tombstone as new as the live row is not cancelled by the live sweep`() {
        val prefs = syncPreferences(
            chapterKeys = setOf("@500|$legacyChapter", "@900|$nonHitomiChapter"),
            mangaKeys = setOf("@500|$legacyManga123", "@900|1|/other"),
        )
        val liveManga = listOf(
            Manga.create().copy(
                id = 1L,
                source = HitomiIdentity.OLD_SOURCE_ID,
                url = "/doujinshi/slug-123.html",
                lastModifiedAt = 500L,
            ),
            Manga.create().copy(id = 2L, source = 1L, url = "/other", lastModifiedAt = 500L),
        )
        val chapters = listOf(
            Chapter.create().copy(id = 10L, mangaId = 1L, url = "/m/ch1", lastModifiedAt = 500L),
        )

        prefs.cancelDeletedMangaForNewerRows(liveMangaTombstoneRows(liveManga))
        prefs.cancelDeletedChaptersForNewerRows(liveChapterTombstoneRows(liveManga, chapters))

        // A snapshot taken just before a deletion saw the row with the same time the tombstone was
        // queued; cancelling on equal time would lose the fresh deletion, so both stay queued. The
        // tombstone newer than its live row (900 > 500) stays queued too.
        assertEquals(setOf("@500|$legacyManga123", "@900|1|/other"), prefs.pendingDeletedMangaKeys.get())
        assertEquals(setOf("@500|$legacyChapter", "@900|$nonHitomiChapter"), prefs.pendingDeletedChapterKeys.get())
    }

    @Test
    fun `an untimed tombstone is cancelled only by a live row with a known newer time`() {
        val prefs = syncPreferences(
            chapterKeys = setOf(legacyChapter, "$delegated|$canonical456\u001f/m/ch2"),
            mangaKeys = setOf(legacyManga123, "1|/untimed-manga"),
        )
        val liveManga = listOf(
            Manga.create().copy(
                id = 1L,
                source = HitomiIdentity.OLD_SOURCE_ID,
                url = "/doujinshi/slug-123.html",
                lastModifiedAt = 0L,
            ),
            Manga.create().copy(id = 2L, source = delegated, url = canonical456, lastModifiedAt = 700L),
            Manga.create().copy(id = 3L, source = 1L, url = "/untimed-manga", lastModifiedAt = 700L),
        )
        val liveChapters = listOf(
            Chapter.create().copy(id = 10L, mangaId = 1L, url = "/m/ch1", lastModifiedAt = 0L),
            Chapter.create().copy(id = 11L, mangaId = 2L, url = "/m/ch2", lastModifiedAt = 700L),
        )

        prefs.cancelDeletedMangaForNewerRows(liveMangaTombstoneRows(liveManga))
        prefs.cancelDeletedChaptersForNewerRows(liveChapterTombstoneRows(liveManga, liveChapters))

        // LastModifiedAt 0 cannot prove the row is newer than any tombstone, so the untimed legacy
        // Hitomi aliases stay; an untimed tombstone with a live row at 700 is cancelled.
        assertEquals(setOf(legacyManga123), prefs.pendingDeletedMangaKeys.get())
        assertEquals(setOf(legacyChapter), prefs.pendingDeletedChapterKeys.get())
    }

    @Test
    fun `remembering duplicate legacy and canonical chapter deletions keeps the newest time in either order`() {
        val canonicalFirst = syncPreferences()
        canonicalFirst.rememberDeletedChapters(
            listOf(
                PendingChapterDeletion(canonicalChapter, 900),
                PendingChapterDeletion(legacyChapter, 100),
            ),
        )
        canonicalFirst.pendingDeletedChapterKeys.get() shouldBe setOf("@100|$legacyChapter", "@900|$canonicalChapter")

        val legacyFirst = syncPreferences()
        legacyFirst.rememberDeletedChapters(
            listOf(
                PendingChapterDeletion(legacyChapter, 100),
                PendingChapterDeletion(canonicalChapter, 900),
            ),
        )
        legacyFirst.pendingDeletedChapterKeys.get() shouldBe setOf("@100|$legacyChapter", "@900|$canonicalChapter")
    }

    @Test
    fun `an existing newer chapter tombstone is preserved and an older one upgraded`() {
        val prefs = syncPreferences(
            chapterKeys = setOf(
                "@300|$legacyChapter",
                "@900|$canonicalChapter",
                "@200|1|/other\u001f/m/ch1",
            ),
        )

        prefs.rememberDeletedChapters(listOf(PendingChapterDeletion(legacyChapter, 500)))

        prefs.pendingDeletedChapterKeys.get() shouldBe setOf(
            "@500|$legacyChapter",
            "@900|$canonicalChapter",
            "@200|1|/other\u001f/m/ch1",
        )
    }

    @Test
    fun `remembering duplicate legacy and canonical manga deletions keeps the newest time in either order`() {
        val canonicalFirst = syncPreferences()
        canonicalFirst.rememberDeletedManga(
            listOf(
                PendingMangaDeletion(canonicalManga123, 900),
                PendingMangaDeletion(legacyManga123, 100),
            ),
        )
        canonicalFirst.pendingDeletedMangaKeys.get() shouldBe
            setOf("@100|$legacyManga123", "@900|$canonicalManga123")

        val legacyFirst = syncPreferences()
        legacyFirst.rememberDeletedManga(
            listOf(
                PendingMangaDeletion(legacyManga123, 100),
                PendingMangaDeletion(canonicalManga123, 900),
            ),
        )
        legacyFirst.pendingDeletedMangaKeys.get() shouldBe
            setOf("@100|$legacyManga123", "@900|$canonicalManga123")
    }

    @Test
    fun `an existing newer manga tombstone is preserved and an older one upgraded`() {
        val prefs = syncPreferences(
            mangaKeys = setOf(
                "@300|$legacyManga123",
                "@900|$canonicalManga123",
                "@200|1|/other",
            ),
        )

        prefs.rememberDeletedManga(listOf(PendingMangaDeletion(legacyManga123, 500)))

        prefs.pendingDeletedMangaKeys.get() shouldBe setOf(
            "@500|$legacyManga123",
            "@900|$canonicalManga123",
            "@200|1|/other",
        )
    }

    @Test
    fun `live chapter rows cancel raw and canonical queued tombstones and keep deleted ones`() {
        val deletedChapter = "1|/deleted\u001f/m/ch1"
        val prefs = syncPreferences(
            chapterKeys = setOf(
                "@500|$legacyChapter",
                "@500|$canonicalChapter",
                "@500|$deletedChapter",
                "garbage",
            ),
        )
        val mangas = listOf(
            Manga.create().copy(
                id = 1L,
                source = HitomiIdentity.OLD_SOURCE_ID,
                url = "/doujinshi/slug-123.html",
                lastModifiedAt = 800L,
            ),
        )
        val chapters = listOf(
            Chapter.create().copy(id = 10L, mangaId = 1L, url = "/m/ch1", lastModifiedAt = 800L),
            Chapter.create().copy(id = 11L, mangaId = 99L, url = "/m/ch1", lastModifiedAt = 800L),
        )
        val liveRows = liveChapterTombstoneRows(mangas, chapters)
        assertEquals(listOf(legacyChapter), liveRows.map { it.key })
        assertEquals(listOf(800L), liveRows.map { it.lastModifiedAt })

        prefs.cancelDeletedChaptersForNewerRows(liveRows)

        // The live chapter is newer than its tombstone, so its raw and canonical aliases are
        // cancelled; the deleted row and the unreadable entry stay queued untouched.
        assertEquals(setOf("@500|$deletedChapter", "garbage"), prefs.pendingDeletedChapterKeys.get())
    }

    @Test
    fun `remembering deletions keeps unreadable and future-format entries while merging aliases and times`() {
        val futureChapter = "%future-format|$canonicalChapter"
        val futureManga = "!future-format|$canonicalManga123"
        val prefs = syncPreferences(
            chapterKeys = setOf("garbage", futureChapter, "@900|$canonicalChapter"),
            mangaKeys = setOf("garbage", futureManga, "@900|$canonicalManga123"),
        )

        prefs.rememberDeletedChapters(listOf(PendingChapterDeletion(legacyChapter, 500)))
        prefs.rememberDeletedManga(listOf(PendingMangaDeletion(legacyManga123, 500)))

        // The unreadable and future-format entries stay byte for byte; the older legacy deletion
        // queues its canonical alias at 500 and never downgrades the existing canonical 900 entry.
        assertEquals(
            setOf("garbage", futureChapter, "@500|$legacyChapter", "@900|$canonicalChapter"),
            prefs.pendingDeletedChapterKeys.get(),
        )
        assertEquals(
            setOf("garbage", futureManga, "@500|$legacyManga123", "@900|$canonicalManga123"),
            prefs.pendingDeletedMangaKeys.get(),
        )
    }

    @Test
    fun `empty pending queues return before iterating incoming keys or live rows`() {
        val prefs = syncPreferences()
        val untouchedKeys = object : AbstractCollection<String>() {
            override val size: Int get() = error("incoming keys iterated")
            override fun isEmpty(): Boolean = false
            override fun iterator(): Iterator<String> = error("incoming keys iterated")
        }
        val untouchedLiveRows = object : AbstractCollection<LiveTombstoneKey>() {
            override val size: Int get() = error("live rows iterated")
            override fun isEmpty(): Boolean = error("live rows checked")
            override fun iterator(): Iterator<LiveTombstoneKey> = error("live rows iterated")
        }

        prefs.cancelDeletedChapters(untouchedKeys)
        prefs.cancelDeletedManga(untouchedKeys)
        prefs.cancelDeletedChaptersForNewerRows(untouchedLiveRows)
        prefs.cancelDeletedMangaForNewerRows(untouchedLiveRows)

        assertTrue(prefs.pendingDeletedChapterKeys.get().isEmpty())
        assertTrue(prefs.pendingDeletedMangaKeys.get().isEmpty())
    }

    @Test
    fun `an untimed legacy entry stays readable as untimed`() {
        val prefs = syncPreferences(
            chapterKeys = setOf(legacyChapter),
            mangaKeys = setOf(legacyManga456),
        )

        assertEquals(
            listOf(PendingChapterDeletion(legacyChapter, null)),
            prefs.pendingChapterDeletions(),
        )
        assertEquals(
            listOf(PendingMangaDeletion(legacyManga456, null)),
            prefs.pendingMangaDeletions(),
        )
        assertNull(parsePendingMangaDeletion(canonical456))
    }

    @Test
    fun `restored cancellation reads pending queues lazily under the lock`() {
        val empty = syncPreferences()
        var invoked = 0
        empty.cancelRestoredMangaTombstones {
            invoked++
            emptyList()
        }
        empty.cancelRestoredChapterTombstones {
            invoked++
            emptyList()
        }
        // Empty queues skip decoding and never invoke the key-building lambdas.
        assertEquals(0, invoked)

        val prefs = syncPreferences(
            chapterKeys = setOf("@500|$legacyChapter"),
            mangaKeys = setOf("@500|$legacyManga123"),
        )
        prefs.cancelRestoredMangaTombstones { pending ->
            invoked++
            assertEquals(listOf(PendingMangaDeletion(legacyManga123, 500)), pending)
            setOf(canonicalManga123)
        }
        prefs.cancelRestoredChapterTombstones { pending ->
            invoked++
            assertEquals(listOf(PendingChapterDeletion(legacyChapter, 500)), pending)
            setOf(canonicalChapter)
        }
        assertEquals(2, invoked)
        assertTrue(prefs.pendingDeletedMangaKeys.get().isEmpty())
        assertTrue(prefs.pendingDeletedChapterKeys.get().isEmpty())
    }

    @Test
    fun `live sweep apply is rejected when a pending queue changed during candidate lookup`() {
        val prefs = syncPreferences(mangaKeys = setOf("@500|$legacyManga123"))
        val snapshot = prefs.pendingTombstoneSnapshot()
        assertEquals(setOf("@500|$legacyManga123"), snapshot.mangaKeys)
        prefs.pendingDeletedMangaKeys.set(setOf("@500|$legacyManga123", "@500|1|/new"))
        val liveRows = listOf(LiveTombstoneKey(legacyManga123, 800L))

        // The stale snapshot is rejected without cancelling anything.
        assertFalse(prefs.applyLiveTombstoneSweep(snapshot, liveRows, emptyList()))
        assertEquals(2, prefs.pendingDeletedMangaKeys.get().size)

        // Retrying from the fresh snapshot applies the same live rows.
        val fresh = prefs.pendingTombstoneSnapshot()
        assertTrue(prefs.applyLiveTombstoneSweep(fresh, liveRows, emptyList()))
        assertEquals(setOf("@500|1|/new"), prefs.pendingDeletedMangaKeys.get())
    }
}
