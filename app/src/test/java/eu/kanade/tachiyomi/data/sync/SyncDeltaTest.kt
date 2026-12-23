package eu.kanade.tachiyomi.data.sync

import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupDeletedItem
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupFeed
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import eu.kanade.tachiyomi.data.sync.service.DeletionItem
import eu.kanade.tachiyomi.data.sync.service.deletionItems
import komikun.hitomi.HitomiIdentity
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.history.service.HistoryTombstoneDeliverability
import tachiyomi.domain.manga.model.Manga

/**
 * Ported from TachiyomiSY (jobobby04/TachiyomiSY#1648).
 */
class SyncDeltaTest {

    private fun manga(url: String, modifiedAt: Long, vararg chapters: BackupChapter) = BackupManga(
        source = 1,
        url = url,
        title = url,
        lastModifiedAt = modifiedAt,
        chapters = chapters.toList(),
    )

    private fun chapter(url: String, modifiedAt: Long) = BackupChapter(
        url = url,
        name = url,
        lastModifiedAt = modifiedAt,
    )

    @Test
    fun `keeps only what changed since the last upload`() {
        val mangas = listOf(
            manga("/old", 10, chapter("/old/1", 10)),
            manga("/touched", 50, chapter("/touched/1", 10), chapter("/touched/2", 50)),
            manga("/chapter-only", 10, chapter("/chapter-only/1", 60)),
            manga("/boundary", 40),
        )

        val delta = changedSince(mangas, since = 40)

        assertEquals(listOf("/touched", "/chapter-only", "/boundary"), delta.map { it.url })
        assertEquals(listOf("/touched/2"), delta[0].chapters.map { it.url })
        assertEquals(listOf("/chapter-only/1"), delta[1].chapters.map { it.url })
        assertTrue(delta[2].chapters.isEmpty())
    }

    @Test
    fun `everything is changed since zero`() {
        val mangas = listOf(manga("/a", 0, chapter("/a/1", 0)), manga("/b", 5))

        assertEquals(2, changedSince(mangas, since = 0).size)
        assertEquals(1, changedSince(mangas, since = 0)[0].chapters.size)
    }

    @Test
    fun `categories compare by content, not identity`() {
        val local = listOf(BackupCategory(name = "Reading", order = 0, id = 3, uid = 7, lastModifiedAt = 10))
        val same = listOf(BackupCategory(name = "Reading", order = 0, id = 9, uid = 7, lastModifiedAt = 99))

        assertFalse(categoriesDiffer(local, same))
        assertTrue(categoriesDiffer(local, listOf(BackupCategory(name = "Renamed", order = 0, uid = 7))))
        assertTrue(categoriesDiffer(local, listOf(BackupCategory(name = "Reading", order = 1, uid = 7))))
        assertTrue(categoriesDiffer(local, emptyList()))
    }

    // A v2 delta response can carry categories but no manga; that must decode as an empty list.
    @Test
    fun `decodes a response without manga`() {
        val bytes = ProtoBuf.encodeToByteArray(
            Backup.serializer(),
            Backup(backupCategories = listOf(BackupCategory(name = "Reading", uid = 7))),
        )

        val decoded = ProtoBuf.decodeFromByteArray(Backup.serializer(), bytes)
        assertTrue(decoded.backupManga.isEmpty())
        assertEquals("Reading", decoded.backupCategories.single().name)

        val empty = ProtoBuf.decodeFromByteArray(Backup.serializer(), ByteArray(0))
        assertTrue(empty.backupManga.isEmpty())
    }

    // The key must match the server's byte for byte, and JSON must not mangle the 0x1f separator.
    // Ported from TachiyomiSY (jobobby04/TachiyomiSY#1658).
    @Test
    fun `chapter tombstone key matches the server key and survives the JSON body`() {
        val key = chapterTombstoneKey(
            sourceId = 9999999999,
            mangaUrl = "/e2e/E2E Alpha/01",
            chapterUrl = "/e2e/E2E Alpha/01/ch01",
        )

        assertEquals(
            "9999999999|/e2e/E2E Alpha/01\u001f/e2e/E2E Alpha/01/ch01",
            key,
        )

        val oddKey = chapterTombstoneKey(
            sourceId = 7,
            mangaUrl = "/manga/t\"a\u0001",
            chapterUrl = "/c/x\n\t—",
        )
        val serializer = ListSerializer(String.serializer())
        assertEquals(
            listOf(oddKey),
            Json.decodeFromString(serializer, Json.encodeToString(serializer, listOf(oddKey))),
        )
    }

    // The manga tombstone key must match the server's `backup.MangaKey` byte for byte.
    @Test
    fun `manga tombstone key matches the server key and survives the JSON body`() {
        val key = mangaTombstoneKey(sourceId = 9999999999, mangaUrl = "/manga/x")

        assertEquals("9999999999|/manga/x", key)

        val oddKey = mangaTombstoneKey(sourceId = 7, mangaUrl = "/manga/t\"a\u0001")
        val serializer = ListSerializer(String.serializer())
        assertEquals(
            listOf(oddKey),
            Json.decodeFromString(serializer, Json.encodeToString(serializer, listOf(oddKey))),
        )
    }

    // KUN -->
    @Test
    fun `hitomi tombstone keys keep the raw source id and url`() {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val english = HitomiIdentity.SOURCE_IDS[1]
        val canonical = "https://hitomi.la/galleries/123.html"

        // Opaque keys: the tombstone key builders never rewrite a legacy Hitomi identity.
        assertEquals(
            "${HitomiIdentity.OLD_SOURCE_ID}|/doujinshi/slug-123.html",
            mangaTombstoneKey(HitomiIdentity.OLD_SOURCE_ID, "/doujinshi/slug-123.html"),
        )
        assertEquals("$delegated|/manga/legacy-slug-123.html", mangaTombstoneKey(delegated, "/manga/legacy-slug-123.html"))
        assertEquals("$delegated|/imageset/other-123.html", mangaTombstoneKey(delegated, "/imageset/other-123.html"))
        assertEquals(
            "${HitomiIdentity.OLD_SOURCE_ID}|/doujinshi/slug-123.html\u001f/m/ch1",
            chapterTombstoneKey(HitomiIdentity.OLD_SOURCE_ID, "/doujinshi/slug-123.html", "/m/ch1"),
        )
        assertEquals("$english|$canonical", mangaTombstoneKey(english, canonical))
        // Non-Hitomi keys stay byte for byte exact.
        assertEquals("42|/manga/slug-123.html", mangaTombstoneKey(42, "/manga/slug-123.html"))
        assertEquals("42|/manga/x\u001f/c", chapterTombstoneKey(42, "/manga/x", "/c"))
    }

    @Test
    fun `a legacy hitomi local deletion queues both its raw key and its canonical alias`() {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"

        assertEquals(
            listOf(
                "${HitomiIdentity.OLD_SOURCE_ID}|/doujinshi/slug-123.html",
                "$delegated|$canonical",
            ),
            mangaDeletionKeys(HitomiIdentity.OLD_SOURCE_ID, "/doujinshi/slug-123.html"),
        )
        assertEquals(
            listOf(
                "$delegated|/manga/legacy-slug-123.html",
                "$delegated|$canonical",
            ),
            mangaDeletionKeys("$delegated|/manga/legacy-slug-123.html"),
        )
        // A canonical Hitomi row and a non-Hitomi row queue only their own key.
        assertEquals(listOf("$delegated|$canonical"), mangaDeletionKeys(delegated, canonical))
        assertEquals(listOf("42|/manga/x"), mangaDeletionKeys(42, "/manga/x"))

        assertEquals(
            listOf(
                "${HitomiIdentity.OLD_SOURCE_ID}|/doujinshi/slug-123.html\u001f/m/ch1",
                "$delegated|$canonical\u001f/m/ch1",
            ),
            chapterDeletionKeys(HitomiIdentity.OLD_SOURCE_ID, "/doujinshi/slug-123.html", "/m/ch1"),
        )
        assertEquals(
            listOf("$delegated|$canonical\u001f/m/ch1"),
            chapterDeletionKeys(delegated, canonical, "/m/ch1"),
        )
        assertEquals(listOf("42|/manga/x\u001f/c"), chapterDeletionKeys(42, "/manga/x", "/c"))
    }

    @Test
    fun `pending manga parse keeps raw hitomi keys and keeps atSeconds`() {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"

        // Parsing is opaque: a legacy key stays exactly as queued, timed or untimed.
        assertEquals(
            PendingMangaDeletion(
                "${HitomiIdentity.OLD_SOURCE_ID}|/doujinshi/slug-123.html",
                1_700_000_000,
            ),
            parsePendingMangaDeletion("@1700000000|${HitomiIdentity.OLD_SOURCE_ID}|/doujinshi/slug-123.html"),
        )
        assertEquals(
            PendingMangaDeletion("${HitomiIdentity.OLD_SOURCE_ID}|/manga/legacy-slug-123.html", null),
            parsePendingMangaDeletion("${HitomiIdentity.OLD_SOURCE_ID}|/manga/legacy-slug-123.html"),
        )
        assertEquals(PendingMangaDeletion("$delegated|$canonical", null), parsePendingMangaDeletion("$delegated|$canonical"))
        // Non-Hitomi and unreadable entries keep their existing behavior.
        assertEquals(PendingMangaDeletion("1|/a", null), parsePendingMangaDeletion("1|/a"))
        assertNull(parsePendingMangaDeletion("@1700|no-separator"))
    }

    @Test
    fun `pending chapter deletion round-trips timed and untimed raw keys`() {
        val legacyKey =
            "${HitomiIdentity.OLD_SOURCE_ID}|/doujinshi/slug-123.html\u001f/m/ch1"

        assertEquals(
            PendingChapterDeletion(legacyKey, 1_700_000_000),
            parsePendingChapterDeletion(PendingChapterDeletion(legacyKey, 1_700_000_000).encode()),
        )
        assertEquals(
            PendingChapterDeletion(legacyKey, 1_700_000_000).encode(),
            "@1700000000|$legacyKey",
        )
        // A bare legacy key from an older build decodes as untimed and stays raw.
        assertEquals(PendingChapterDeletion(legacyKey, null), parsePendingChapterDeletion(legacyKey))
        assertEquals(legacyKey, PendingChapterDeletion(legacyKey, null).encode())
        assertEquals(legacyKey, PendingChapterDeletion(legacyKey, 0).encode())
        // Unreadable entry forms are dropped rather than guessed.
        assertNull(parsePendingChapterDeletion("garbage"))
        assertNull(parsePendingChapterDeletion("@1700000000|no-separator"))
        assertNull(parsePendingChapterDeletion("@0|1|/m\u001f/m/ch1"))
    }

    @Test
    fun `a wire chapter tombstone keeps its action time`() {
        // field 1 (kind) as "chapter", then `int64 at = 4` = 1234.
        val payload = byteArrayOf(0x0A, 0x07) + "chapter".toByteArray() + byteArrayOf(0x20, 0xD2.toByte(), 0x09)
        val item = ProtoBuf.decodeFromByteArray(BackupDeletedItem.serializer(), payload)

        assertEquals("chapter", item.kind)
        assertEquals(1234L, item.at)
        assertEquals(
            listOf(ChapterTombstone(1, "/m", "/m/ch1", atSeconds = 1234)),
            deletionPlan(listOf(item.copy(key = "1|/m\u001f/m/ch1"))).chapters,
        )
    }

    @Test
    fun `a timed chapter deletion item carries at and an untimed one omits it`() {
        val json = Json { encodeDefaults = true }
        val serializer = ListSerializer(DeletionItem.serializer())
        val timed = deletionItems(
            chapters = listOf(PendingChapterDeletion("c1", 1_700_000_000)),
            mangas = emptyList(),
        )
        assertEquals(
            listOf(DeletionItem("chapter", "c1", at = 1_700_000_000)),
            timed,
        )
        assertEquals(
            """[{"kind":"chapter","key":"c1","at":1700000000}]""",
            json.encodeToString(serializer, timed),
        )

        val untimed = deletionItems(
            chapters = listOf(PendingChapterDeletion("c1", null)),
            mangas = emptyList(),
        )
        assertEquals(
            """[{"kind":"chapter","key":"c1"}]""",
            json.encodeToString(serializer, untimed),
        )
        val zeroTime = deletionItems(
            chapters = listOf(PendingChapterDeletion("c1", 0)),
            mangas = emptyList(),
        )
        assertEquals(
            """[{"kind":"chapter","key":"c1"}]""",
            json.encodeToString(serializer, zeroTime),
        )
    }

    @Test
    fun `force push matches a canonical local hitomi manga to a legacy remote entry`() {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val remote = BackupManga(
            source = delegated,
            url = "/doujinshi/slug-123.html",
            history = listOf(BackupHistory(url = "/m/1", lastRead = 10)),
            customTitle = "Remote title",
            customInfoIncluded = true,
        )
        val local = BackupManga(source = delegated, url = canonical, title = "Local title")

        val uploaded = preserveForcePushSections(
            localManga = listOf(local),
            remoteManga = listOf(remote),
            settings = SyncSettings(history = false, customInfo = false),
        ).single()

        assertEquals(listOf(BackupHistory(url = "/m/1", lastRead = 10)), uploaded.history)
        assertEquals("Remote title", uploaded.customTitle)
        assertEquals(canonical, uploaded.url)
        // Inputs stay untouched, including the legacy remote identity.
        assertEquals(canonical, local.url)
        assertTrue(local.history.isEmpty())
        assertEquals("/doujinshi/slug-123.html", remote.url)
    }

    @Test
    fun `a complete remote chapter list marks local-only chapters as removed`() {
        assertEquals(
            setOf("/c2"),
            missingRemoteChapterUrls(listOf("/c1", "/c2"), listOf("/c1")),
        )
        assertEquals(
            emptySet<String>(),
            missingRemoteChapterUrls(listOf("/c1"), listOf("/c1", "/c2")),
        )
    }

    @Test
    fun `a v2 upload drops the history rows a local removal reset`() {
        val emptied = BackupManga(
            source = 1,
            url = "/a",
            history = listOf(BackupHistory(url = "/a/1", lastRead = 0)),
        )
        val mixed = BackupManga(
            source = 1,
            url = "/m",
            history = listOf(
                BackupHistory(url = "/m/1", lastRead = 0),
                BackupHistory(url = "/m/2", lastRead = 100),
            ),
        )

        dropTombstonedHistory(listOf(emptied, mixed))

        // A `lastRead = 0` row loses the server's version-first history merge and would hand the
        // live entry back, so the v2 upload carries only the entries that still have a read date.
        assertEquals(emptyList<String>(), emptied.history.map { it.url })
        assertEquals(listOf("/m/2"), mixed.history.map { it.url })
        assertEquals(100L, mixed.history.single().lastRead)
    }

    @Test
    fun `a local category missing from the snapshot is returned and a listed one is kept`() {
        val local = listOf(
            Category(id = 3L, name = "Reading", order = 0L, flags = 0L, hidden = false, uid = 12L),
            // matched by uid only: the peer renamed it and this device has not restored that yet
            Category(id = 4L, name = "Old name", order = 1L, flags = 0L, hidden = false, uid = 13L),
            // matched by name only: the peer assigned it a uid this device never saw
            Category(id = 5L, name = "Kept", order = 2L, flags = 0L, hidden = false, uid = 0L),
        )
        val uploaded = local.map { BackupCategory(name = it.name, order = it.order, id = it.id, uid = it.uid) }
        val snapshot = listOf(
            BackupCategory(name = "Renamed", order = 1, id = 4, uid = 13),
            BackupCategory(name = "Kept", order = 2, id = 5, uid = 15),
        )

        assertEquals(
            listOf(3L),
            categoriesMissingFromSnapshot(local, snapshot, uploaded, requireUploaded = true).map { it.id },
        )
    }

    @Test
    fun `a category created after the upload was built is not a deletion`() {
        val late = Category(id = 9L, name = "Added mid-sync", order = 0L, flags = 0L, hidden = false, uid = 99L)
        val uploaded = listOf(BackupCategory(name = "Reading", order = 0, id = 3, uid = 12))
        val snapshot = listOf(BackupCategory(name = "Reading", order = 0, id = 3, uid = 12))

        // A full v2 snapshot only says "deleted" about a category the server was told about.
        assertEquals(
            emptyList<Long>(),
            categoriesMissingFromSnapshot(listOf(late), snapshot, uploaded, requireUploaded = true).map { it.id },
        )
        // The historical v1 comparison has no upload to consult and keeps its behaviour.
        assertEquals(
            listOf(9L),
            categoriesMissingFromSnapshot(listOf(late), snapshot, uploaded, requireUploaded = false).map { it.id },
        )
    }

    @Test
    fun `a forced full sync uploads everything even when the service does not need it`() {
        assertTrue(shouldUploadFullLibrary(forceFull = true, serviceNeedsFullSync = false))
        assertTrue(shouldUploadFullLibrary(forceFull = true, serviceNeedsFullSync = true))
    }

    @Test
    fun `the service request alone still triggers a full upload`() {
        assertTrue(shouldUploadFullLibrary(forceFull = false, serviceNeedsFullSync = true))
        assertFalse(shouldUploadFullLibrary(forceFull = false, serviceNeedsFullSync = false))
    }

    @Test
    fun `mergeSyncCategories preserves local categories when v2 delta is empty`() {
        val local = listOf(
            BackupCategory(name = "Reading", order = 0, uid = 1),
            BackupCategory(name = "Completed", order = 1, uid = 2),
        )
        val remote = emptyList<BackupCategory>()

        val merged = mergeSyncCategories(local, remote, protocolV2 = true)

        assertEquals(2, merged.size)
        assertEquals(listOf("Reading", "Completed"), merged.map { it.name })
        assertEquals(listOf(0L, 1L), merged.map { it.order })
    }

    @Test
    fun `mergeSyncCategories merges remote updates into local by UID in v2`() {
        val local = listOf(
            BackupCategory(name = "Reading", order = 0, uid = 1),
            BackupCategory(name = "Plan to read", order = 1, uid = 2),
        )
        val remote = listOf(
            BackupCategory(name = "Reading Renamed", order = 0, uid = 1),
        )

        val merged = mergeSyncCategories(local, remote, protocolV2 = true)

        assertEquals(2, merged.size)
        assertEquals(listOf("Reading Renamed", "Plan to read"), merged.map { it.name })
    }

    @Test
    fun `mergeSyncCategories appends new remote categories in v2`() {
        val local = listOf(
            BackupCategory(name = "Reading", order = 0, uid = 1),
        )
        val remote = listOf(
            BackupCategory(name = "On Hold", order = 1, uid = 3),
        )

        val merged = mergeSyncCategories(local, remote, protocolV2 = true)

        assertEquals(2, merged.size)
        assertEquals(listOf("Reading", "On Hold"), merged.map { it.name })
    }

    @Test
    fun `mergeSyncCategories falls back to local in v1 when remote is empty`() {
        val local = listOf(
            BackupCategory(name = "Reading", order = 0, uid = 1),
        )
        val remote = emptyList<BackupCategory>()

        val merged = mergeSyncCategories(local, remote, protocolV2 = false)

        assertEquals(listOf("Reading"), merged.map { it.name })
    }

    @Test
    fun `mergeSyncCategories uses remote in v1 when remote is present`() {
        val local = listOf(
            BackupCategory(name = "Reading", order = 0, uid = 1),
        )
        val remote = listOf(
            BackupCategory(name = "Remote Category", order = 0, uid = 5),
        )

        val merged = mergeSyncCategories(local, remote, protocolV2 = false)

        assertEquals(listOf("Remote Category"), merged.map { it.name })
    }

    @Test
    fun `mergeSyncCategories deduplicates categories by normalized name and converges UIDs`() {
        val local = listOf(
            BackupCategory(name = "Action", order = 0, uid = 222222222),
        )
        // Remote has category with same name but different UID (from another device)
        val remote = listOf(
            BackupCategory(name = "action", order = 0, uid = 111111111),
        )

        val merged = mergeSyncCategories(local, remote, protocolV2 = true)

        assertEquals(1, merged.size)
        assertEquals("action", merged.single().name)
        assertEquals(111111111L, merged.single().uid)
    }

    @Test
    fun `mergeSyncCategories collapses duplicate remote categories with differing UIDs`() {
        val local = listOf(
            BackupCategory(name = "Action", order = 0, uid = 222222222),
        )
        // Remote from server has accumulated two categories with same name and different UIDs
        val remote = listOf(
            BackupCategory(name = "Action", order = 0, uid = 111111111),
            BackupCategory(name = "action", order = 1, uid = 222222222),
        )

        val merged = mergeSyncCategories(local, remote, protocolV2 = true)

        assertEquals(1, merged.size)
        assertEquals("Action".lowercase(), merged.single().name.lowercase())
    }

    @Test
    fun `encodes and decodes backup with extension stores and feeds`() {
        val backup = Backup(
            backupExtensionStores = listOf(
                BackupExtensionStore(
                    indexUrl = "https://example.com/repo/index.min.json",
                    name = "Example Repo",
                ),
            ),
            backupFeeds = listOf(
                BackupFeed(
                    source = 100L,
                    global = true,
                ),
            ),
        )
        val bytes = ProtoBuf.encodeToByteArray(Backup.serializer(), backup)
        val decoded = ProtoBuf.decodeFromByteArray(Backup.serializer(), bytes)

        assertEquals(1, decoded.backupExtensionStores.size)
        assertEquals("Example Repo", decoded.backupExtensionStores[0].name)
        assertEquals("https://example.com/repo/index.min.json", decoded.backupExtensionStores[0].indexUrl)

        assertEquals(1, decoded.backupFeeds.size)
        assertEquals(100L, decoded.backupFeeds[0].source)
        assertTrue(decoded.backupFeeds[0].global)
    }

    @Test
    fun `force push preserves disabled manga payload sections from the server`() {
        val remote = BackupManga(
            source = 1,
            url = "/m",
            history = listOf(BackupHistory(url = "/m/1", lastRead = 10)),
            tracking = listOf(BackupTracking(syncId = 2, title = "remote track")),
            categories = listOf(3),
            customTitle = "Remote title",
            customStatus = 2,
            customInfoIncluded = true,
        )
        val local = BackupManga(source = 1, url = "/m", title = "Local title")

        val uploaded = preserveForcePushSections(
            localManga = listOf(local),
            remoteManga = listOf(remote),
            settings = SyncSettings(
                categories = false,
                tracking = false,
                history = false,
                customInfo = false,
            ),
        ).single()

        assertEquals(remote.history, uploaded.history)
        assertEquals(remote.tracking, uploaded.tracking)
        assertEquals(remote.categories, uploaded.categories)
        assertEquals("Remote title", uploaded.customTitle)
        assertEquals(2, uploaded.customStatus)
        assertEquals(true, uploaded.customInfoIncluded)
        // The local input keeps its enabled payload and the remote input keeps its values.
        assertTrue(local.history.isEmpty())
        assertTrue(local.tracking.isEmpty())
        assertTrue(local.categories.isEmpty())
        assertEquals(null, local.customTitle)
        assertEquals(0, local.customStatus)
        assertEquals(null, local.customInfoIncluded)
    }

    @Test
    fun `force push copies disabled sections from coalesced duplicate remote entries`() {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val legacy = "/doujinshi/slug-123.html"
        val remoteStale = BackupManga(
            source = HitomiIdentity.OLD_SOURCE_ID,
            url = legacy,
            title = "old",
            version = 2,
            lastModifiedAt = 20,
            history = listOf(BackupHistory(url = "/old", lastRead = 10)),
            categories = listOf(1),
            customTitle = "old",
            customStatus = 1,
        )
        val remoteLive = BackupManga(
            source = delegated,
            url = canonical,
            title = "live",
            version = 5,
            lastModifiedAt = 50,
            history = listOf(BackupHistory(url = "/live", lastRead = 20)),
            tracking = listOf(BackupTracking(syncId = 2, title = "track")),
            categories = listOf(3),
            customTitle = "live",
            customStatus = 2,
            customInfoIncluded = true,
        )
        val localLegacy = BackupManga(source = HitomiIdentity.OLD_SOURCE_ID, url = legacy, title = "local old")
        val localCanonical = BackupManga(source = delegated, url = canonical, title = "local live")

        val uploaded = preserveForcePushSections(
            localManga = listOf(localLegacy, localCanonical),
            remoteManga = listOf(remoteStale, remoteLive),
            settings = SyncSettings(
                categories = false,
                tracking = false,
                history = false,
                customInfo = false,
            ),
        )

        for (local in uploaded) {
            assertEquals(delegated, local.source)
            assertEquals(canonical, local.url)
            assertEquals(listOf("/old", "/live"), local.history.map { it.url })
            assertEquals(remoteLive.tracking, local.tracking)
            assertEquals(listOf(1L, 3L), local.categories)
            assertEquals("live", local.customTitle)
            assertEquals(2, local.customStatus)
            assertEquals(true, local.customInfoIncluded)
        }
        // Inputs stay untouched: legacy local identity/sections and both remote entries.
        assertEquals(HitomiIdentity.OLD_SOURCE_ID, localLegacy.source)
        assertEquals(legacy, localLegacy.url)
        assertTrue(localLegacy.history.isEmpty())
        assertEquals(delegated, localCanonical.source)
        assertEquals(canonical, localCanonical.url)
        assertTrue(localCanonical.history.isEmpty())
        assertEquals(HitomiIdentity.OLD_SOURCE_ID, remoteStale.source)
        assertEquals(legacy, remoteStale.url)
        assertEquals(delegated, remoteLive.source)
        assertEquals(canonical, remoteLive.url)
    }

    @Test
    fun `force push keeps local manga payload sections when they are enabled`() {
        val remote = BackupManga(
            source = 1,
            url = "/m",
            history = listOf(BackupHistory(url = "/m/1", lastRead = 10)),
            tracking = listOf(BackupTracking(syncId = 2, title = "remote track")),
            categories = listOf(3),
            customTitle = "Remote title",
        )
        val local = BackupManga(source = 1, url = "/m", title = "Local title")

        val uploaded = preserveForcePushSections(
            localManga = listOf(local),
            remoteManga = listOf(remote),
            settings = SyncSettings(),
        ).single()

        assertTrue(uploaded.history.isEmpty())
        assertTrue(uploaded.tracking.isEmpty())
        assertTrue(uploaded.categories.isEmpty())
        assertEquals(null, uploaded.customTitle)
        assertEquals("Local title", local.title)
    }

    @Test
    fun `a force push raises manga, chapter and category versions in the upload`() {
        val category = BackupCategory(name = "Reading", uid = 7, version = 2, lastModifiedAt = 10)
        val backup = Backup(
            backupManga = listOf(
                BackupManga(
                    source = 1,
                    url = "/m",
                    version = 3,
                    lastModifiedAt = 10,
                    favoriteModifiedAt = 20,
                    chapters = listOf(BackupChapter(url = "/m/1", lastModifiedAt = 5)),
                ),
            ),
            backupCategories = listOf(category),
        )

        val raised = applyForcePushVersions(
            backup = backup,
            forceVersion = 1_700_000_000_000,
            forceModifiedAt = 1_600_000_000,
            forceFavoriteAt = 1_700_000_001,
            bumpCategories = true,
        )

        val manga = raised.backupManga.single()
        assertEquals(1_700_000_000_000L, manga.version)
        assertEquals(1_600_000_000L, manga.lastModifiedAt)
        assertEquals(1_700_000_001L, manga.favoriteModifiedAt)
        assertEquals(1_700_000_000_000L, manga.chapters.single().version)
        assertEquals(1_600_000_000L, manga.chapters.single().lastModifiedAt)
        assertEquals(1_700_000_000_000L, raised.backupCategories.single().version)
        assertEquals(1_600_000_000L, raised.backupCategories.single().lastModifiedAt)
        // The input snapshot and its children are unchanged.
        assertEquals(3L, backup.backupManga.single().version)
        assertEquals(10L, backup.backupManga.single().lastModifiedAt)
        assertEquals(20L, backup.backupManga.single().favoriteModifiedAt)
        assertEquals(0L, backup.backupManga.single().chapters.single().version)
        assertEquals(5L, backup.backupManga.single().chapters.single().lastModifiedAt)
        assertEquals(2L, category.version)
        assertEquals(10L, category.lastModifiedAt)
    }

    @Test
    fun `a force push leaves categories alone when category sync is disabled`() {
        val category = BackupCategory(name = "Reading", uid = 7, version = 42, lastModifiedAt = 99)
        val backup = Backup(
            backupManga = listOf(BackupManga(source = 1, url = "/m", version = 9, lastModifiedAt = 99)),
            backupCategories = listOf(category),
        )

        val raised = applyForcePushVersions(
            backup = backup,
            forceVersion = 1_700_000_000_000,
            forceModifiedAt = 1_600_000_000,
            forceFavoriteAt = 1_700_000_001,
            bumpCategories = false,
        )

        // The upload carries the server's categories as-is; only the manga/chapter rows are raised.
        assertEquals(42L, raised.backupCategories.single().version)
        assertEquals(99L, raised.backupCategories.single().lastModifiedAt)
        assertEquals(1_700_000_000_000L, raised.backupManga.single().version)
        assertEquals(1_600_000_000L, raised.backupManga.single().lastModifiedAt)
        assertEquals(9L, backup.backupManga.single().version)
        assertEquals(99L, backup.backupManga.single().lastModifiedAt)
    }

    @Test
    fun `clearing disabled sections keeps the enabled ones for the restore`() {
        val manga = BackupManga(
            source = 1,
            url = "/m",
            history = listOf(BackupHistory(url = "/m/1", lastRead = 10)),
            tracking = listOf(BackupTracking(syncId = 2, title = "track")),
            categories = listOf(3),
            customTitle = "Custom title",
            customArtist = "Artist",
            customAuthor = "Author",
            customThumbnailUrl = "https://example.com/cover.jpg",
            customDescription = "Description",
            customGenre = listOf("Action"),
            customStatus = 2,
            customAltTitles = listOf("Other"),
            customScore = 87,
            customInfoIncluded = true,
        )
        val backup = Backup(backupManga = listOf(manga))

        // History and custom info are disabled; tracking and categories are enabled.
        val cleared = clearDisabledSectionsForRestore(
            backup,
            SyncSettings(history = false, tracking = true, customInfo = false, categories = true),
        ).backupManga.single()

        assertTrue(cleared.history.isEmpty())
        assertEquals(listOf(BackupTracking(syncId = 2, title = "track")), cleared.tracking)
        assertEquals(listOf(3L), cleared.categories)
        assertEquals(null, cleared.customTitle)
        assertEquals(null, cleared.customArtist)
        assertEquals(null, cleared.customAuthor)
        assertEquals(null, cleared.customThumbnailUrl)
        assertEquals(null, cleared.customDescription)
        assertEquals(null, cleared.customGenre)
        assertEquals(0, cleared.customStatus)
        assertEquals(null, cleared.customAltTitles)
        assertEquals(null, cleared.customScore)
        assertEquals(false, cleared.customInfoIncluded)
        // The input backup's manga keeps its disabled sections.
        assertEquals(listOf(BackupHistory(url = "/m/1", lastRead = 10)), manga.history)
        assertEquals("Custom title", manga.customTitle)
        assertEquals(2, manga.customStatus)
        assertEquals(87, manga.customScore)
        assertEquals(true, manga.customInfoIncluded)
    }

    @Test
    fun `clearing nothing keeps every section`() {
        val manga = BackupManga(
            source = 1,
            url = "/m",
            history = listOf(BackupHistory(url = "/m/1", lastRead = 10)),
            tracking = listOf(BackupTracking(syncId = 2, title = "track")),
            customTitle = "Custom title",
            customStatus = 2,
            customInfoIncluded = true,
        )

        val cleared = clearDisabledSectionsForRestore(Backup(backupManga = listOf(manga)), SyncSettings())
            .backupManga.single()

        assertEquals(1, cleared.history.size)
        assertEquals(1, cleared.tracking.size)
        assertEquals("Custom title", cleared.customTitle)
        assertEquals(2, cleared.customStatus)
        assertEquals(true, cleared.customInfoIncluded)
        assertEquals(1, manga.history.size)
        assertEquals("Custom title", manga.customTitle)
    }

    @Test
    fun `an older payload that omits chapter flags and notes is not a change`() {
        val local = Manga.create().copy(chapterFlags = 5, notes = "local note", version = 10, lastModifiedAt = 100)
        // An older client never sent these fields, so they decode as defaults.
        val remote = BackupManga(source = 1, url = "/m", version = 10, lastModifiedAt = 100)

        assertFalse(mangaPayloadFieldsDiffer(local, remote))
    }

    @Test
    fun `a newer payload that clears chapter flags and notes is a change`() {
        val local = Manga.create().copy(chapterFlags = 5, notes = "local note", version = 10, lastModifiedAt = 100)
        val remote = BackupManga(source = 1, url = "/m", version = 11, lastModifiedAt = 100)

        assertTrue(mangaPayloadFieldsDiffer(local, remote))
    }

    @Test
    fun `a non-default payload field is a change even at the same version`() {
        val local = Manga.create().copy(chapterFlags = 0, notes = "", version = 10, lastModifiedAt = 100)
        val remote = BackupManga(
            source = 1,
            url = "/m",
            chapterFlags = 5,
            notes = "remote note",
            version = 10,
            lastModifiedAt = 50,
        )

        assertTrue(mangaPayloadFieldsDiffer(local, remote))
    }

    @Test
    fun `a different viewer flags field is always a change`() {
        val local = Manga.create().copy(viewerFlags = 1, version = 10)
        val remote = BackupManga(source = 1, url = "/m", viewer_flags = 2, version = 5)

        assertTrue(mangaPayloadFieldsDiffer(local, remote))
    }

    @Test
    fun `only a SyncYomi run resumes a pending force push`() {
        assertTrue(resumesPendingForcePush(pendingForcePush = true, isSyncYomi = true))
        assertFalse(resumesPendingForcePush(pendingForcePush = true, isSyncYomi = false))
        assertFalse(resumesPendingForcePush(pendingForcePush = false, isSyncYomi = true))
    }

    @Test
    fun `a missing snapshot only aborts an established server that needs preservation`() {
        assertTrue(
            forcePushMissingSnapshotIsFatal(
                needsSnapshot = true,
                snapshotAvailable = false,
                hadRemoteSync = true,
            ),
        )
        // A brand-new server has nothing to preserve.
        assertFalse(
            forcePushMissingSnapshotIsFatal(
                needsSnapshot = true,
                snapshotAvailable = false,
                hadRemoteSync = false,
            ),
        )
        // Nothing was disabled, so no snapshot was needed.
        assertFalse(
            forcePushMissingSnapshotIsFatal(
                needsSnapshot = false,
                snapshotAvailable = false,
                hadRemoteSync = true,
            ),
        )
        assertFalse(
            forcePushMissingSnapshotIsFatal(
                needsSnapshot = true,
                snapshotAvailable = true,
                hadRemoteSync = true,
            ),
        )
    }

    @Test
    fun `only client errors that cannot succeed by retrying are permanent force push failures`() {
        assertTrue(isPermanentForcePushFailure(400, permanent = false))
        assertTrue(isPermanentForcePushFailure(401, permanent = false))
        assertTrue(isPermanentForcePushFailure(403, permanent = false))
        assertTrue(isPermanentForcePushFailure(413, permanent = false))
        assertTrue(isPermanentForcePushFailure(422, permanent = false))
        // Request timeout and rate limiting are transient.
        assertFalse(isPermanentForcePushFailure(408, permanent = false))
        assertFalse(isPermanentForcePushFailure(429, permanent = false))
        // The server may have committed before a 5xx, and an unknown failure may be a lost response.
        assertFalse(isPermanentForcePushFailure(500, permanent = false))
        assertFalse(isPermanentForcePushFailure(null, permanent = false))
        assertTrue(isPermanentForcePushFailure(null, permanent = true))
        assertTrue(isPermanentForcePushFailure(413, permanent = true))
    }
    // KUN <--

    // SY -->
    // KUN -->
    private fun local(
        favorite: Boolean = true,
        version: Long = 3,
        chapters: List<Chapter> = listOf(Chapter.create().copy(url = "/c1", version = 2)),
        lastRead: Map<String, Long> = mapOf("/c1" to 100L),
    ) = LocalMangaState(
        manga = Manga.create().copy(favorite = favorite, version = version),
        chapters = chapters,
        categoryOrders = emptySet(),
        lastReadByChapterUrl = lastRead,
    )

    private fun remote(
        favorite: Boolean = true,
        version: Long = 3,
        history: List<BackupHistory> = listOf(BackupHistory(url = "/c1", lastRead = 100L)),
    ) = BackupManga(
        source = 1,
        url = "/m",
        favorite = favorite,
        version = version,
        chapters = listOf(BackupChapter(url = "/c1", version = 2)),
        history = history,
    )

    @Test
    fun `an unchanged manga needs no restore`() {
        assertFalse(needsRestore(local(), remote()))
    }

    @Test
    fun `a library removal from the server needs a restore`() {
        assertTrue(needsRestore(local(favorite = true), remote(favorite = false)))
    }

    @Test
    fun `a newer manga version needs a restore`() {
        assertTrue(needsRestore(local(version = 3), remote(version = 4)))
    }

    @Test
    fun `a chapter version change needs a restore`() {
        assertTrue(needsRestore(local(chapters = listOf(Chapter.create().copy(url = "/c1", version = 1))), remote()))
    }

    @Test
    fun `newer reading history alone needs a restore`() {
        assertTrue(needsRestore(local(), remote(history = listOf(BackupHistory(url = "/c1", lastRead = 200L)))))
    }

    @Test
    fun `older reading history needs no restore`() {
        assertFalse(needsRestore(local(), remote(history = listOf(BackupHistory(url = "/c1", lastRead = 50L)))))
    }

    @Test
    fun `stranded history tombstones are dropped only on a verdict`() {
        // UNDELIVERABLE is a verdict: no request will ever read the markers.
        assertTrue(dropsStrandedHistoryTombstones(HistoryTombstoneDeliverability.UNDELIVERABLE))
        // UNKNOWN is not: the probe for the current host has not answered yet, and the run this
        // decides for is about to ask. A sweep here would discard a queue the answer may deliver,
        // and the reset rows cannot be turned back into tombstones.
        assertFalse(dropsStrandedHistoryTombstones(HistoryTombstoneDeliverability.UNKNOWN))
        // A deliverable queue is obviously kept.
        assertFalse(dropsStrandedHistoryTombstones(HistoryTombstoneDeliverability.DELIVERABLE))
    }
    // KUN <--
    // SY <--
}
