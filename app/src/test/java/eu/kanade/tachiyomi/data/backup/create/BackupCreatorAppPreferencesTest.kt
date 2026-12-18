// KUN -->
package eu.kanade.tachiyomi.data.backup.create

import android.content.Context
import eu.kanade.tachiyomi.data.backup.BackupFileValidator
import eu.kanade.tachiyomi.data.backup.create.creators.CategoriesBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.ExtensionStoresBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.FeedBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.MangaBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.PreferenceBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.SavedSearchBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.SourceCategoriesBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.SourcesBackupCreator
import io.mockk.mockk
import komikun.titlefilter.TitleFilterConfig
import komikun.titlefilter.TitleFilterPattern
import komikun.titlefilter.TitleFilterPatternType
import komikun.titlefilter.TitleFilterPreferences
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.backup.service.BackupPreferences
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.interactor.GetMergedManga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager

class BackupCreatorAppPreferencesTest {

    private val globalKeys = setOf(
        TitleFilterPreferences.KEY_STRIP_LEADING_BRACKETS,
        TitleFilterPreferences.KEY_STRIP_TRAILING_BRACKETS,
        TitleFilterPreferences.KEY_PATTERNS,
    )

    private val perSourceKeys = setOf(
        TitleFilterPreferences.sourceEnabledKey(42L),
        TitleFilterPreferences.sourceConfigKey(42L),
    )

    private val privateKey = Preference.privateKey("secret_value")

    private fun store(): PreferenceStore {
        val store = InMemoryPreferenceStore()
        val titleFilter = TitleFilterPreferences(store)
        titleFilter.setGlobalConfig(
            TitleFilterConfig(
                stripLeadingBrackets = true,
                stripTrailingBrackets = true,
                patterns = listOf(TitleFilterPattern(TitleFilterPatternType.PREFIX, "[x]")),
            ),
        )
        titleFilter.setSourceOverrideEnabled(42L, true)
        titleFilter.setSourceConfig(42L, TitleFilterConfig(stripTrailingBrackets = true))
        store.getBoolean("sync_library_entries", false).set(true)
        store.getString(privateKey, "").set("private")
        return store
    }

    private fun creator(store: PreferenceStore): BackupCreator {
        val rawValueStore = object : PreferenceStore by store {
            override fun getAll(): Map<String, *> = store.getAll().mapValues { (_, value) ->
                if (value is Preference<*>) value.get() else value
            }
        }
        val preferenceBackupCreator = PreferenceBackupCreator(mockk<SourceManager>(relaxed = true), rawValueStore)
        return BackupCreator(
            isAutoBackup = false,
            context = mockk<Context>(relaxed = true),
            parser = ProtoBuf,
            getFavorites = mockk<GetFavorites>(relaxed = true),
            backupPreferences = mockk<BackupPreferences>(relaxed = true),
            mangaRepository = mockk<MangaRepository>(relaxed = true),
            categoriesBackupCreator = mockk<CategoriesBackupCreator>(relaxed = true),
            mangaBackupCreator = mockk<MangaBackupCreator>(relaxed = true),
            preferenceBackupCreator = preferenceBackupCreator,
            extensionStoresBackupCreator = mockk<ExtensionStoresBackupCreator>(relaxed = true),
            sourcesBackupCreator = mockk<SourcesBackupCreator>(relaxed = true),
            backupFileValidator = mockk<BackupFileValidator>(relaxed = true),
            feedBackupCreator = mockk<FeedBackupCreator>(relaxed = true),
            savedSearchBackupCreator = mockk<SavedSearchBackupCreator>(relaxed = true),
            sourceCategoriesBackupCreator = mockk<SourceCategoriesBackupCreator>(relaxed = true),
            getMergedManga = mockk<GetMergedManga>(relaxed = true),
            webhookNotifier = mockk(relaxed = true),
            categoryRepository = mockk(relaxed = true),
            getMergedMangaById = mockk(relaxed = true),
        )
    }

    @Test
    fun `app settings only keep global title filters and other app preferences`() {
        val options = BackupOptions(appSettings = true, sourceSettings = false)

        val keys = creator(store()).backupAppPreferences(options).map { it.key }.toSet()

        assertEquals(globalKeys + setOf("sync_library_entries"), keys)
    }

    @Test
    fun `source settings only keep per-source title filters and drop other app preferences`() {
        val options = BackupOptions(appSettings = false, sourceSettings = true, privateSettings = true)

        val keys = creator(store()).backupAppPreferences(options).map { it.key }.toSet()

        assertEquals(perSourceKeys, keys)
    }

    @Test
    fun `both settings keep every app preference and private preferences follow app settings`() = runTest {
        val backupCreator = creator(store())
        val bothOn = BackupOptions(appSettings = true, sourceSettings = true, privateSettings = true)
        val bothOff = BackupOptions(appSettings = false, sourceSettings = false, privateSettings = true)

        val keys = backupCreator.backupAppPreferences(bothOn).map { it.key }.toSet()

        assertEquals(globalKeys + perSourceKeys + setOf("sync_library_entries", privateKey), keys)
        // Per-source keys stay in the app preference list, never as extension source preferences.
        assertTrue(backupCreator.backupSourcePreferences(bothOn).isEmpty())
        assertTrue(backupCreator.backupAppPreferences(bothOff).isEmpty())
    }

    @Test
    fun `app settings keep other app preferences even when private preferences are excluded`() {
        val options = BackupOptions(appSettings = true, sourceSettings = false, privateSettings = false)

        val keys = creator(store()).backupAppPreferences(options).map { it.key }.toSet()

        assertEquals(globalKeys + setOf("sync_library_entries"), keys)
        assertTrue(privateKey !in keys)
    }
}
// KUN <--
