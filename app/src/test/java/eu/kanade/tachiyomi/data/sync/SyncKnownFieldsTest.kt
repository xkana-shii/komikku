// KUN -->
package eu.kanade.tachiyomi.data.sync

import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.sync.models.SyncSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore

/**
 * The fields a sync upload carries, the header that tells a server so, and the parts whose turning
 * on has to raise the versions of the manga that hold them.
 */
class SyncKnownFieldsTest {

    private val manga = setOf("manga", "chapter", "history")

    private fun numbers(header: String?) = header!!.removePrefix("manga=").split(",").map { it.toInt() }

    @Test
    fun `a new manga field has to be given to an option or left to every upload`() {
        assertEquals(
            mapOf(
                "source" to 1, "url" to 2, "title" to 3, "artist" to 4, "author" to 5, "description" to 6,
                "genre" to 7, "status" to 8, "thumbnailUrl" to 9, "dateAdded" to 13, "viewer" to 14,
                "chapters" to 16, "categories" to 17, "tracking" to 18, "favorite" to 100,
                "chapterFlags" to 101, "viewer_flags" to 103, "history" to 104, "updateStrategy" to 105,
                "lastModifiedAt" to 106, "favoriteModifiedAt" to 107, "excludedScanlators" to 108,
                "version" to 109, "notes" to 110, "initialized" to 111, "memo" to 112,
                "altTitles" to 114, "banner" to 115, "language" to 116, "contentRating" to 117, "score" to 118,
                "readingMode" to 119, "votes" to 120, "originalLanguage" to 121, "externalLinks" to 122,
                "trackers" to 123, "views" to 124, "likes" to 125, "followers" to 126, "extraInfo" to 127,
                "nextUpdate" to 128, "mihonIncludedLanguages" to 129,
                "mergedEntries" to 600, "flatMetadata" to 601, "customStatus" to 602,
                "customThumbnailUrl" to 603, "scanlatorPriority" to 614,
                "blacklistedChapters" to 615, "scanlatorRangeRules" to 616,
                "smartScanlatorMergeOverride" to 618, "scanlatorSettingsPresent" to 620, "customTitle" to 800, "customArtist" to 801, "customAuthor" to 802,
                "customDescription" to 804, "customGenre" to 805, "customInfoIncluded" to 10000,
                "mergedMangaReferencesIncluded" to 10001, "mergeSettings" to 10002,
                "includedLanguages" to 20000, "customAltTitles" to 20001, "customScore" to 20002,
            ),
            mangaFieldNumbers(),
        )
    }

    @Test
    fun `with every option on the header lists every field the upload writes`() {
        assertEquals(
            "manga=1,2,3,4,5,6,7,8,9,13,14,16,17,18,100,101,103,104,105,106,107,108,109,110,111,112," +
                "114,115,116,117,118,119,120,121,122,123,124,125,126,127,128,600,602,603,614,615,616,618,620,800,801,802,804,805," +
                "10000,10001,10002,20000,20001,20002",
            knownFieldsHeader(SyncSettings(), manga),
        )
    }

    @Test
    fun `fields the upload never writes are not listed whatever the options`() {
        // The fork's creator writes favoriteModifiedAt, so only the legacy flat metadata is never uploaded.
        // Mihon's language filter is only read (KNS).
        assertEquals(listOf("flatMetadata", "mihonIncludedLanguages"), mangaFieldsNeverUploaded())
        assertEquals(emptyList<String>(), mangaFieldsNeverUploaded() - mangaFieldNumbers().keys)

        val listed = numbers(knownFieldsHeader(SyncSettings(), manga))

        assertFalse(601 in listed)
        assertFalse(129 in listed)
        assertTrue(107 in listed)
    }

    @Test
    fun `no header is sent to a server that does not keep manga fields`() {
        assertNull(knownFieldsHeader(SyncSettings(), emptySet()))
        assertNull(knownFieldsHeader(SyncSettings(categories = false), setOf("chapter", "history")))
    }

    @Test
    fun `categories turned off leave field 17 out of the header`() {
        assertEquals(
            "manga=1,2,3,4,5,6,7,8,9,13,14,16,18,100,101,103,104,105,106,107,108,109,110,111,112," +
                "114,115,116,117,118,119,120,121,122,123,124,125,126,127,128,600,602,603,614,615,616,618,620,800,801,802,804,805," +
                "10000,10001,10002,20000,20001,20002",
            knownFieldsHeader(SyncSettings(categories = false), manga),
        )
    }

    @Test
    fun `tracking and custom info turned off leave their fields out`() {
        assertEquals(
            "manga=1,2,3,4,5,6,7,8,9,13,14,16,17,100,101,103,104,105,106,107,108,109,110,111,112," +
                "114,115,116,117,118,119,120,121,122,123,124,125,126,127,128,600,614,615,616,618,620,10000,10001,10002,20000",
            knownFieldsHeader(SyncSettings(tracking = false, customInfo = false), manga),
        )
    }

    @Test
    fun `the upload and its header are planned from the same options`() {
        val options = SyncSettings(
            categories = false,
            tracking = false,
            customInfo = false,
            chapters = false,
            history = false,
            savedSearchesFeeds = false,
            sourceCategories = false,
        )

        val plan = mangaUploadPlan(options, manga)

        assertEquals(
            listOf(false, false, false, false, false),
            plan.backupOptions.run { listOf(categories, tracking, customInfo, chapters, history) },
        )
        assertEquals(false, plan.backupOptions.savedSearchesFeeds)
        assertEquals(false, plan.backupOptions.sourceCategories)
        assertEquals(knownFieldsHeader(options, manga), plan.knownFields)
        assertEquals(emptyList<Int>(), numbers(plan.knownFields).filter { it in listOf(16, 17, 18, 104, 800) })
    }

    @Test
    fun `a plan with every option on uploads every part and lists it`() {
        val plan = mangaUploadPlan(SyncSettings(), manga)

        assertTrue(plan.backupOptions.run { categories && tracking && customInfo && chapters && history && libraryEntries })
        assertTrue(numbers(plan.knownFields).containsAll(listOf(16, 17, 18, 104, 800, 10000, 10001, 10002)))
    }

    @Test
    fun `without a record of the parts synced only categories that are on count as turned on`() {
        val firstSync = mangaPartsTurnedOn(previous = null, now = SyncSettings().mangaPartsSynced())

        assertEquals(listOf(true, false, false), firstSync.run { listOf(categories, tracking, customInfo) })
        assertEquals(false, mangaPartsTurnedOn(previous = null, now = SyncSettings(categories = false).mangaPartsSynced()).any)
    }

    @Test
    fun `a part turned on since the last sync is found`() {
        val on = SyncSettings().mangaPartsSynced()
        val categoriesOff = SyncSettings(categories = false).mangaPartsSynced()

        assertTrue(mangaPartsTurnedOn(previous = categoriesOff, now = on).categories)
        assertEquals(false, mangaPartsTurnedOn(previous = categoriesOff, now = on).tracking)
        assertEquals(false, mangaPartsTurnedOn(previous = on, now = categoriesOff).any)
        assertEquals(false, mangaPartsTurnedOn(previous = on, now = on).any)
        assertTrue(mangaPartsTurnedOn(previous = emptySet(), now = on).run { categories && tracking && customInfo })
    }

    @Test
    fun `chapters and history turned off leave fields 16 and 104 out`() {
        val listed = numbers(knownFieldsHeader(SyncSettings(chapters = false, history = false), manga))

        assertEquals(mangaFieldNumbers().values.toSet() - setOf(16, 104, 129, 601), listed.toSet())
    }

    @Test
    fun `the fields the server reads are listed whatever is turned off`() {
        val switches = listOf(true, false)
        switches.forEach { chapters ->
            switches.forEach { categories ->
                switches.forEach { tracking ->
                    switches.forEach { history ->
                        switches.forEach { customInfo ->
                            val options = SyncSettings(
                                chapters = chapters,
                                categories = categories,
                                tracking = tracking,
                                history = history,
                                customInfo = customInfo,
                            )
                            val header = knownFieldsHeader(options, manga)!!
                            assertTrue(numbers(header).containsAll(listOf(1, 2, 106, 107, 109)), header)
                            assertTrue(numbers(header).containsAll(listOf(10000, 10001, 10002)), header)
                            assertEquals(numbers(header).sorted(), numbers(header), header)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `every field an option leaves out is a field of the manga`() {
        val everythingOff = SyncSettings(
            chapters = false,
            categories = false,
            tracking = false,
            history = false,
            customInfo = false,
        )

        assertEquals(emptyList<String>(), mangaFieldsLeftOut(everythingOff) - mangaFieldNumbers().keys)
    }

    @Test
    fun `only an answer merged by the server with categories synced and field keeping lists every category`() {
        assertTrue(listsEveryCategory())
        assertFalse(listsEveryCategory(syncsCategories = false))
        assertFalse(listsEveryCategory(protocolV2 = false))
        assertFalse(listsEveryCategory(features = emptySet()))
        assertFalse(listsEveryCategory(features = setOf("items", "parts")))
        assertFalse(listsEveryCategory(kinds = emptySet()))
        assertFalse(listsEveryCategory(kinds = setOf("chapter")))
    }

    @Test
    fun `the parts of a manga last synced are unknown until recorded`() {
        val preferences = SyncPreferences(InMemoryPreferenceStore())

        assertNull(preferences.syncedMangaParts())

        preferences.setSyncedMangaParts(emptySet())
        assertEquals(emptySet<String>(), preferences.syncedMangaParts())

        preferences.setSyncedMangaParts(setOf("categories"))
        assertEquals(setOf("categories"), preferences.syncedMangaParts())
    }

    private fun listsEveryCategory(
        protocolV2: Boolean = true,
        syncsCategories: Boolean = true,
        features: Set<String> = setOf("items", FEATURE_ONLY_LISTED_CATEGORIES_CLEAR),
        kinds: Set<String> = setOf(KNOWN_FIELDS_KIND_MANGA),
    ) = answerListsEveryMangaCategory(protocolV2, syncsCategories, features, kinds)
}
// KUN <--
