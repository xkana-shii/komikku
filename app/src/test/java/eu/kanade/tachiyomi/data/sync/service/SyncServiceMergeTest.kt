package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import komikun.hitomi.HitomiIdentity
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference

class SyncServiceMergeTest {

    // KUN -->
    private var syncSettings = SyncSettings()
    // KUN <--

    private val syncPreferences = mockk<SyncPreferences>(relaxed = true) {
        every { uniqueDeviceID() } returns "device"
        // KUN --> this fork's merge reads the sync settings, whose defaults sync everything
        every { getSyncSettings() } answers { syncSettings }
        every { lastSyncTimestamp } returns InMemoryPreference("last_sync_timestamp", null, 0L)
        // KUN <--
    }

    private val service = object : SyncService(mockk(), Json, syncPreferences) {
        // KUN --> this fork's sync protocol needs the full/delta flag and returns a SyncResult
        override suspend fun doSync(syncData: SyncData, full: Boolean, itemsMode: Boolean, knownFields: String?): SyncResult =
            error("not used by this test")
        // KUN <--

        fun merge(local: Backup, remote: Backup) = mergeSyncData(SyncData(backup = local), SyncData(backup = remote))
    }

    private val categories = listOf(BackupCategory(name = "Reading", order = 1))

    private fun manga(
        favorite: Boolean,
        version: Long,
        favoriteModifiedAt: Long?,
        categories: List<Long> = emptyList(),
        dateAdded: Long = 0,
    ) = BackupManga(source = 1, url = "/manga/1", title = "Manga").apply {
        this.favorite = favorite
        this.version = version
        this.favoriteModifiedAt = favoriteModifiedAt
        this.categories = categories
        this.dateAdded = dateAdded
    }

    private fun mergedManga(local: BackupManga, remote: BackupManga): BackupManga {
        val merged = service.merge(
            local = Backup(backupManga = listOf(local), backupCategories = categories),
            remote = Backup(backupManga = listOf(remote), backupCategories = categories),
        )
        return merged.backup!!.backupManga.single()
    }

    @Test
    fun `a removal survives a later library update on the other device`() {
        // The other device refreshed the entry after this one removed it, so its version is higher
        val local = manga(favorite = false, version = 3, favoriteModifiedAt = 200)
        val remote = manga(favorite = true, version = 5, favoriteModifiedAt = 100, categories = listOf(1))

        val merged = mergedManga(local, remote)

        merged.favorite shouldBe false
        merged.favoriteModifiedAt shouldBe 200
        merged.version shouldBe 5
    }

    @Test
    fun `a re-add on the other device wins over an older removal with a higher version`() {
        val local = manga(favorite = false, version = 5, favoriteModifiedAt = 100)
        val remote = manga(favorite = true, version = 3, favoriteModifiedAt = 200, categories = listOf(1), dateAdded = 42)

        val merged = mergedManga(local, remote)

        merged.favorite shouldBe true
        merged.favoriteModifiedAt shouldBe 200
        merged.dateAdded shouldBe 42
        merged.categories shouldContainExactly listOf(1L)
    }

    @Test
    fun `the newer version keeps its library state when it also changed it last`() {
        val local = manga(favorite = true, version = 5, favoriteModifiedAt = 200, categories = listOf(1))
        val remote = manga(favorite = false, version = 3, favoriteModifiedAt = 100)

        val merged = mergedManga(local, remote)

        merged.favorite shouldBe true
        merged.categories shouldContainExactly listOf(1L)
    }

    @Test
    fun `a missing library change time counts as the oldest`() {
        val local = manga(favorite = true, version = 5, favoriteModifiedAt = null)
        val remote = manga(favorite = false, version = 3, favoriteModifiedAt = 100)

        mergedManga(local, remote).favorite shouldBe false
    }

    @Test
    fun `a legacy hitomi url merges with the canonical entry and converges`() {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val local = BackupManga(source = delegated, url = canonical, title = "Manga").apply {
            favorite = true
            version = 5
            favoriteModifiedAt = 100
            lastModifiedAt = 10
        }
        val remote = BackupManga(source = delegated, url = "/doujinshi/slug-123.html", title = "Manga").apply {
            favorite = true
            version = 3
            favoriteModifiedAt = 50
            lastModifiedAt = 5
        }

        val merged = mergedManga(local, remote)

        merged.source shouldBe delegated
        merged.url shouldBe canonical
        merged.version shouldBe 5
        // KUN -->
        // Coalescing copies the entries: the legacy input stays untouched and the result converges.
        local.url shouldBe canonical
        remote.url shouldBe "/doujinshi/slug-123.html"
        // KUN <--
    }

    @Test
    fun `a canonical remote hitomi entry merges with a legacy local entry`() {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val local = BackupManga(source = delegated, url = "/manga/legacy-slug-123.html", title = "Manga").apply {
            favorite = true
            version = 3
            favoriteModifiedAt = 50
            lastModifiedAt = 5
        }
        val remote = BackupManga(source = delegated, url = canonical, title = "Manga").apply {
            favorite = true
            version = 5
            favoriteModifiedAt = 100
            lastModifiedAt = 10
        }

        val merged = mergedManga(local, remote)

        merged.source shouldBe delegated
        merged.url shouldBe canonical
        merged.version shouldBe 5
        // KUN -->
        local.url shouldBe "/manga/legacy-slug-123.html"
        remote.url shouldBe canonical
        // KUN <--
    }

    @Test
    fun `the old hitomi source id merges into the first delegated source`() {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val local = BackupManga(
            source = HitomiIdentity.OLD_SOURCE_ID,
            url = "/imageset/slug-123.html",
            title = "Manga",
        ).apply {
            favorite = true
            version = 3
            lastModifiedAt = 5
        }
        val remote = BackupManga(source = delegated, url = canonical, title = "Manga").apply {
            favorite = true
            version = 5
            lastModifiedAt = 10
        }

        val merged = mergedManga(local, remote)

        merged.source shouldBe delegated
        merged.url shouldBe canonical
        merged.version shouldBe 5
    }

    @Test
    fun `the same hitomi gallery under two language source ids does not merge`() {
        val all = HitomiIdentity.SOURCE_IDS.first()
        val english = HitomiIdentity.SOURCE_IDS[1]
        val canonical = "https://hitomi.la/galleries/123.html"
        val local = BackupManga(source = all, url = canonical, title = "Manga").apply {
            favorite = true
            version = 5
            lastModifiedAt = 10
        }
        val remote = BackupManga(source = english, url = "/doujinshi/slug-123.html", title = "Manga").apply {
            favorite = true
            version = 3
            lastModifiedAt = 5
        }

        val merged = service.merge(
            local = Backup(backupManga = listOf(local), backupCategories = categories),
            remote = Backup(backupManga = listOf(remote), backupCategories = categories),
        ).backup!!.backupManga

        merged.size shouldBe 2
        merged.single { it.source == all }.url shouldBe canonical
        merged.single { it.source == english }.url shouldBe canonical
    }

    @Test
    fun `non-hitomi urls merge exactly as before`() {
        val local = BackupManga(source = 42, url = "/doujinshi/slug-123.html", title = "Manga").apply {
            favorite = true
            version = 2
            lastModifiedAt = 5
        }
        val remote = BackupManga(source = 42, url = "/doujinshi/slug-123.html", title = "Manga").apply {
            favorite = true
            version = 5
            lastModifiedAt = 10
        }

        val merged = mergedManga(local, remote)

        merged.source shouldBe 42
        merged.url shouldBe "/doujinshi/slug-123.html"
        merged.version shouldBe 5
    }

    @Test
    fun `duplicate local and remote hitomi entries coalesce without dropping chapters`() {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val legacy = "/doujinshi/slug-123.html"
        val localCanonical = BackupManga(
            source = delegated,
            url = canonical,
            title = "Local live",
            version = 5,
            lastModifiedAt = 100,
        ).apply {
            favorite = true
            favoriteModifiedAt = 100
            chapters = listOf(
                BackupChapter(
                    url = "/c1",
                    name = "/c1",
                    read = true,
                    version = 5,
                    lastModifiedAt = 100,
                ),
            )
        }
        val localLegacy = BackupManga(
            source = HitomiIdentity.OLD_SOURCE_ID,
            url = legacy,
            title = "Local stale",
            version = 2,
            lastModifiedAt = 20,
        ).apply {
            favorite = false
            favoriteModifiedAt = 50
            chapters = listOf(
                BackupChapter(url = "/c2", name = "/c2", version = 2, lastModifiedAt = 20),
            )
        }
        val remoteLegacy = BackupManga(
            source = HitomiIdentity.OLD_SOURCE_ID,
            url = legacy,
            title = "Remote legacy",
            version = 4,
            lastModifiedAt = 40,
        ).apply {
            favorite = true
            favoriteModifiedAt = 80
            chapters = listOf(
                BackupChapter(url = "/c3", name = "/c3", version = 4, lastModifiedAt = 40),
            )
        }
        val remoteCanonical = BackupManga(
            source = delegated,
            url = canonical,
            title = "Remote canonical",
            version = 3,
            lastModifiedAt = 30,
        ).apply {
            favorite = true
            favoriteModifiedAt = 70
            chapters = listOf(
                BackupChapter(url = "/c1", name = "/c1", read = false, version = 1, lastModifiedAt = 10),
            )
        }

        val merged = service.merge(
            local = Backup(backupManga = listOf(localCanonical, localLegacy), backupCategories = categories),
            remote = Backup(backupManga = listOf(remoteLegacy, remoteCanonical), backupCategories = categories),
        ).backup!!.backupManga

        merged.size shouldBe 1
        val manga = merged.single()
        manga.source shouldBe delegated
        manga.url shouldBe canonical
        // Local won the merge (version 5 vs 4); duplicate chapters on both sides survive.
        manga.version shouldBe 5L
        manga.title shouldBe "Local live"
        manga.chapters.map { it.url } shouldContainExactly listOf("/c1", "/c2", "/c3")
    }

    @Test
    fun `merge leaves both input snapshots and their chapter objects unchanged`() {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val legacy = "/doujinshi/slug-123.html"
        val local = BackupManga(source = delegated, url = canonical, title = "Local", version = 5, lastModifiedAt = 10)
            .apply {
                favorite = true
                favoriteModifiedAt = 100
                categories = listOf(1)
                chapters = listOf(
                    BackupChapter(
                        url = "/c1",
                        name = "Local c1",
                        read = true,
                        bookmark = false,
                        lastPageRead = 7,
                        version = 2,
                        lastModifiedAt = 20,
                    ),
                )
            }
        val remote = BackupManga(source = delegated, url = legacy, title = "Remote", version = 3, lastModifiedAt = 5)
            .apply {
                favorite = false
                favoriteModifiedAt = 200
                categories = listOf(1)
                chapters = listOf(
                    BackupChapter(
                        url = "/c1",
                        name = "Remote c1",
                        read = false,
                        bookmark = true,
                        lastPageRead = 0,
                        version = 1,
                        lastModifiedAt = 10,
                    ),
                    BackupChapter(url = "/c2", name = "Remote c2", read = false, version = 1, lastModifiedAt = 10),
                )
            }
        val localChapter = local.chapters.single()
        val remoteChapters = remote.chapters.toList()

        val merged = mergedManga(local, remote)

        assertEquals(legacy, remote.url)
        assertEquals(canonical, local.url)
        assertEquals(listOf("/c1", "/c2"), merged.chapters.map { it.url })
        // The merged output owns new chapter objects, never aliasing the input children.
        assertNotSame(local, merged)
        assertNotSame(localChapter, merged.chapters.first())
        assertNotSame(remoteChapters[0], merged.chapters.first())
        assertNotSame(remoteChapters[1], merged.chapters.last())
        // Both input snapshots keep their fields and children.
        assertEquals("Local", local.title)
        assertEquals(5L, local.version)
        assertTrue(local.favorite)
        assertEquals(100L, local.favoriteModifiedAt)
        assertEquals(listOf(1L), local.categories)
        assertEquals(listOf("/c1"), local.chapters.map { it.url })
        assertTrue(localChapter.read)
        assertEquals(7L, localChapter.lastPageRead)
        assertEquals("Local c1", localChapter.name)
        assertEquals("Remote", remote.title)
        assertEquals(3L, remote.version)
        assertFalse(remote.favorite)
        assertEquals(200L, remote.favoriteModifiedAt)
        assertEquals(listOf(1L), remote.categories)
        assertEquals(listOf("/c1", "/c2"), remote.chapters.map { it.url })
        assertFalse(remoteChapters[0].read)
        assertTrue(remoteChapters[0].bookmark)
        assertEquals(0L, remoteChapters[0].lastPageRead)
        assertEquals(1L, remoteChapters[1].version)
    }

    // KUN -->
    private fun pref(key: String, value: String) = BackupPreference(key, StringPreferenceValue(value))

    private fun mergedPreferences(
        local: List<BackupPreference>,
        remote: List<BackupPreference>,
    ): Map<String, BackupPreference> {
        return service.merge(
            local = Backup(backupPreferences = local),
            remote = Backup(backupPreferences = remote),
        ).backup!!.backupPreferences.associateBy { it.key }
    }

    @Test
    fun `merge keeps local per-source title filters and app preferences when both sections are on`() {
        syncSettings = SyncSettings(appSettings = true, sourceSettings = true)
        val merged = mergedPreferences(
            local = listOf(
                pref("pref_title_filter_patterns", "[]"),
                pref("pref_title_filter_source_42", "{\"local\":true}"),
                pref("other_app_preference", "local"),
            ),
            remote = listOf(pref("pref_title_filter_patterns", "[\"remote\"]")),
        )

        assertEquals(
            setOf(
                "pref_title_filter_patterns",
                "pref_title_filter_source_42",
                "other_app_preference",
            ),
            merged.keys,
        )
        assertEquals("[\"remote\"]", (merged.getValue("pref_title_filter_patterns").value as StringPreferenceValue).value)
    }

    @Test
    fun `merge drops local per-source title filters when source settings are off`() {
        syncSettings = SyncSettings(appSettings = true, sourceSettings = false)
        val merged = mergedPreferences(
            local = listOf(
                pref("pref_title_filter_patterns", "[]"),
                pref("pref_title_filter_source_42", "{\"local\":true}"),
                pref("other_local_preference", "local"),
            ),
            remote = listOf(
                pref("pref_title_filter_patterns", "[\"remote\"]"),
                pref("remote_app_preference", "remote"),
            ),
        )

        assertFalse("pref_title_filter_source_42" in merged)
        assertEquals(
            setOf("pref_title_filter_patterns", "other_local_preference", "remote_app_preference"),
            merged.keys,
        )
        assertEquals("remote", (merged.getValue("remote_app_preference").value as StringPreferenceValue).value)
    }

    @Test
    fun `merge keeps local per-source title filters when only source settings are on`() {
        syncSettings = SyncSettings(appSettings = false, sourceSettings = true)
        val merged = mergedPreferences(
            local = listOf(
                pref("pref_title_filter_patterns", "[]"),
                pref("pref_title_filter_source_42", "{\"local\":true}"),
                pref("other_local_preference", "local"),
            ),
            remote = listOf(
                pref("remote_app_preference", "remote"),
            ),
        )

        assertEquals(
            setOf("pref_title_filter_source_42", "remote_app_preference"),
            merged.keys,
        )
        assertEquals("remote", (merged.getValue("remote_app_preference").value as StringPreferenceValue).value)
    }

    @Test
    fun `merge returns remote app preferences unchanged when both app and source sections are off`() {
        syncSettings = SyncSettings(appSettings = false, sourceSettings = false)
        val remote = listOf(
            pref("pref_title_filter_patterns", "[\"remote\"]"),
            pref("pref_title_filter_source_42", "{\"remote\":true}"),
        )
        val merged = mergedPreferences(
            local = listOf(
                pref("pref_title_filter_patterns", "[]"),
                pref("pref_title_filter_source_42", "{\"local\":true}"),
            ),
            remote = remote,
        )

        assertEquals(remote.associateBy { it.key }, merged)
    }

    @Test
    fun `source preference branch is unchanged when source settings are off`() {
        val local = Backup(
            backupSourcePreferences = listOf(
                BackupSourcePreferences(
                    sourceKey = "1",
                    prefs = listOf(pref("a", "local"), pref("b", "local")),
                ),
            ),
        )
        val remote = Backup(
            backupSourcePreferences = listOf(
                BackupSourcePreferences(
                    sourceKey = "1",
                    prefs = listOf(pref("a", "remote")),
                ),
            ),
        )
        syncSettings = SyncSettings(appSettings = false, sourceSettings = false)

        val off = service.merge(local, remote).backup!!.backupSourcePreferences

        off shouldBe remote.backupSourcePreferences

        syncSettings = SyncSettings(appSettings = false, sourceSettings = true)
        val on = service.merge(local, remote).backup!!.backupSourcePreferences
        val mergedPrefs = on.single().prefs.associate { it.key to (it.value as StringPreferenceValue).value }
        mergedPrefs shouldBe mapOf("a" to "remote", "b" to "local")
    }
    // KUN <--

    @Test
    fun `a merged saved search keeps the local reorder while remote-only searches insert`() {
        // The local device moved Reading to position 2; the older remote snapshot still has it at 1
        // with different content. Local order/content must survive, while a search only the remote
        // carries is inserted with the order the remote sent.
        val local = BackupSavedSearch(name = "Reading", query = "local", filterList = "[]", source = 7L, order = 2)
        val remote = BackupSavedSearch(name = "Reading", query = "remote", filterList = "[]", source = 7L, order = 1)
        val remoteOnly = BackupSavedSearch(name = "Remote only", query = "new", filterList = "[]", source = 7L, order = 4)

        val merged = service.merge(
            local = Backup(backupSavedSearches = listOf(local)),
            remote = Backup(backupSavedSearches = listOf(remote, remoteOnly)),
        ).backup!!.backupSavedSearches

        merged.size shouldBe 2
        merged.single { it.name == "Reading" } shouldBe local
        merged.single { it.name == "Remote only" } shouldBe remoteOnly
    }
}
