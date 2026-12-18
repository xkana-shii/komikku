package eu.kanade.tachiyomi.data.sync

import eu.kanade.domain.sync.SyncPreferences
import komikun.hitomi.HitomiIdentity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference

/**
 * Runtime normalization of the pending tombstone queues: a legacy Hitomi chapter or manga key
 * queued by an older build is normalized when read and sent, and the canonical acknowledgement
 * still removes the old raw entry. Unreadable and non-Hitomi keys stay untouched.
 */
class SyncHitomiTombstoneQueueTest {

    private val delegated = HitomiIdentity.SOURCE_IDS.first()
    private val canonical123 = "https://hitomi.la/galleries/123.html"
    private val canonical456 = "https://hitomi.la/galleries/456.html"
    private val chapterLegacy = "${HitomiIdentity.OLD_SOURCE_ID}|/doujinshi/slug-123.html\u001f/m/ch1"
    private val chapterCanonical = "$delegated|$canonical123\u001f/m/ch1"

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
    fun `pending chapter keys normalize on read, persist, and forget by either form`() {
        val prefs = syncPreferences(chapterKeys = setOf(chapterLegacy, "garbage"))

        assertEquals(setOf(chapterCanonical, "garbage"), prefs.pendingDeletedChapters())
        // Normalizing read rewrites the stored queue in place.
        assertEquals(setOf(chapterCanonical, "garbage"), prefs.pendingDeletedChapterKeys.get())

        // A legacy forget key removes the canonical stored key.
        prefs.forgetDeletedChapters(listOf(chapterLegacy))
        assertEquals(setOf("garbage"), prefs.pendingDeletedChapterKeys.get())
    }

    @Test
    fun `a canonical chapter acknowledgement removes an old raw legacy entry and keeps non-hitomi`() {
        val nonHitomi = "1|/m\u001f/m/ch1"
        val prefs = syncPreferences(chapterKeys = setOf(chapterLegacy, nonHitomi))

        prefs.forgetDeletedChapters(listOf(chapterCanonical))

        assertEquals(setOf(nonHitomi), prefs.pendingDeletedChapterKeys.get())
    }

    @Test
    fun `remembering a chapter tombstone normalizes legacy keys and dedupes normalized forms`() {
        val prefs = syncPreferences(chapterKeys = setOf(chapterLegacy))

        prefs.rememberDeletedChapters(listOf(chapterCanonical, "1|/m\u001f/m/ch1"))

        assertEquals(setOf(chapterCanonical, "1|/m\u001f/m/ch1"), prefs.pendingDeletedChapterKeys.get())
    }

    @Test
    fun `pending manga tombstones parse to canonical keys and acknowledge old raw entries`() {
        val timedRaw = "@1700000000|${HitomiIdentity.OLD_SOURCE_ID}|/doujinshi/slug-123.html"
        val bareRaw = "${HitomiIdentity.OLD_SOURCE_ID}|/manga/legacy-456.html"
        val prefs = syncPreferences(mangaKeys = setOf(timedRaw, bareRaw))

        val parsed = prefs.pendingMangaDeletions()
        assertEquals(
            setOf(
                PendingMangaDeletion("$delegated|$canonical123", 1_700_000_000),
                PendingMangaDeletion("$delegated|$canonical456", null),
            ),
            parsed.toSet(),
        )

        // The canonical key the server acknowledges removes the timed raw entry.
        prefs.forgetDeletedManga(listOf("$delegated|$canonical123"))
        assertEquals(
            listOf(PendingMangaDeletion("$delegated|$canonical456", null)),
            prefs.pendingMangaDeletions(),
        )
        assertFalse(timedRaw in prefs.pendingDeletedMangaKeys.get())
        assertTrue(bareRaw in prefs.pendingDeletedMangaKeys.get())
    }

    @Test
    fun `forgetting a legacy manga tombstone key removes the canonical stored entry`() {
        val prefs = syncPreferences(mangaKeys = setOf("$delegated|$canonical123"))

        prefs.forgetDeletedManga(listOf("${HitomiIdentity.OLD_SOURCE_ID}|/doujinshi/slug-123.html"))

        assertTrue(prefs.pendingMangaDeletions().isEmpty())
    }

    @Test
    fun `remembering a legacy hitomi manga deletion stores the canonical key`() {
        val prefs = syncPreferences()

        prefs.rememberDeletedManga(
            listOf(PendingMangaDeletion("${HitomiIdentity.OLD_SOURCE_ID}|/doujinshi/slug-123.html", 500)),
        )

        assertEquals(
            listOf(PendingMangaDeletion("$delegated|$canonical123", 500)),
            prefs.pendingMangaDeletions(),
        )
        assertEquals(setOf("@500|$delegated|$canonical123"), prefs.pendingDeletedMangaKeys.get())
    }
}
