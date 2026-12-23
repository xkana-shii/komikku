// KUN -->
package eu.kanade.tachiyomi.data.backup.restore

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.work.WorkManager
import eu.kanade.domain.connections.service.ConnectionsPreferences
import eu.kanade.tachiyomi.data.backup.BackupDecoder
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.models.BooleanPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.restore.restorers.CategoriesRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.ExtensionStoreRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.FeedRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.PreferenceRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.SavedSearchRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.SourceCategoriesRestorer
import eu.kanade.tachiyomi.data.download.DownloadCache
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import komikun.titlefilter.TitleFilterConfig
import komikun.titlefilter.TitleFilterPreferences
import kotlinx.coroutines.test.runTest
import mihon.app.di.AppGraph
import mihon.core.metro.GraphProvider
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.service.CategoryIdPreferences
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.history.service.HistoryPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.source.repository.StubSourceRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.upcoming.service.UpcomingPreferences
import tachiyomi.domain.updates.service.UpdatesPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.util.concurrent.ConcurrentHashMap

class BackupRestorerSourcePreferencesTest {

    private val globalPreference = BackupPreference(
        TitleFilterPreferences.KEY_PATTERNS,
        StringPreferenceValue("[]"),
    )

    private val sourcePreference = BackupPreference(
        TitleFilterPreferences.sourceConfigKey(42L),
        StringPreferenceValue("{\"stripTrailingBrackets\":true}"),
    )

    private val sourceEnabledPreference = BackupPreference(
        TitleFilterPreferences.sourceEnabledKey(42L),
        BooleanPreferenceValue(true),
    )

    private val otherPreference = BackupPreference(
        "some_other_app_preference",
        BooleanPreferenceValue(true),
    )

    private val allAppPreferences = listOf(
        globalPreference,
        sourcePreference,
        sourceEnabledPreference,
        otherPreference,
    )

    private val perSourceTitlePreferences = listOf(
        sourcePreference,
        sourceEnabledPreference,
    )

    private val otherAppPreferences = listOf(
        globalPreference,
        otherPreference,
    )

    private val sourceGroup = BackupSourcePreferences(
        sourceKey = "1",
        prefs = listOf(BackupPreference("extension_preference", BooleanPreferenceValue(true))),
    )

    private fun notifier(): BackupNotifier {
        val notifier = mockk<BackupNotifier>(relaxed = true)
        coEvery { notifier.showRestoreProgress(any(), any(), any(), any()) } returns
            mockk<NotificationCompat.Builder>(relaxed = true)
        return notifier
    }

    private fun restorer(
        notifier: BackupNotifier,
        preferenceRestorer: PreferenceRestorer,
        backup: Backup,
    ): BackupRestorer {
        val backupDecoder = mockk<BackupDecoder>()
        every { backupDecoder.decodeRestoreMetadata(any()) } returns BackupDecoder.Metadata(0, backup)
        return BackupRestorer(
            notifier = notifier,
            isSync = false,
            removeMissingChaptersBefore = null,
            context = mockk<Context>(relaxed = true),
            downloadCache = mockk<DownloadCache>(relaxed = true),
            categoriesRestorer = mockk<CategoriesRestorer>(relaxed = true),
            preferenceRestorer = preferenceRestorer,
            extensionStoreRestorer = mockk<ExtensionStoreRestorer>(relaxed = true),
            mangaRestorer = mockk<MangaRestorer>(relaxed = true),
            backupDecoder = backupDecoder,
            sourceManager = mockk<SourceManager>(relaxed = true),
            stubSourceRepository = mockk<StubSourceRepository>(relaxed = true),
            savedSearchRestorer = mockk<SavedSearchRestorer>(relaxed = true),
            webhookNotifier = mockk(relaxed = true),
            feedRestorer = mockk<FeedRestorer>(relaxed = true),
            sourceCategoriesRestorer = mockk<SourceCategoriesRestorer>(relaxed = true),
        )
    }

    private fun realPreferenceRestorer(
        store: PreferenceStore,
        context: Context = mockk<Context>(relaxed = true),
    ): PreferenceRestorer {
        val idStore = InMemoryPreferenceStore()
        val categoryIdPreferences = CategoryIdPreferences(
            libraryPreferences = LibraryPreferences(idStore),
            downloadPreferences = DownloadPreferences(idStore),
            historyPreferences = HistoryPreferences(idStore),
            updatesPreferences = UpdatesPreferences(idStore),
            upcomingPreferences = UpcomingPreferences(idStore),
            connectionsPreferences = ConnectionsPreferences(idStore),
        )
        return PreferenceRestorer(
            context = context,
            getCategories = mockk<GetCategories>(relaxed = true),
            categoryIdPreferences = categoryIdPreferences,
            preferenceStore = store,
        )
    }

    private fun options(appSettings: Boolean, sourceSettings: Boolean) = RestoreOptions(
        libraryEntries = false,
        categories = false,
        appSettings = appSettings,
        extensionStores = false,
        sourceSettings = sourceSettings,
        savedSearchesFeeds = false,
        sourceCategories = false,
    )

    private suspend fun restore(
        backup: Backup,
        options: RestoreOptions,
        notifier: BackupNotifier = notifier(),
        preferenceRestorer: PreferenceRestorer = mockk(relaxed = true),
    ) {
        restorer(notifier, preferenceRestorer, backup).restore(
            uri = mockk<Uri>(),
            options = options,
        )
    }

    @Test
    fun `both sections on restore app and source preferences and per-source title filters`() = runTest {
        val notifier = notifier()
        val preferenceRestorer = mockk<PreferenceRestorer>(relaxed = true)
        val backup = Backup(
            backupPreferences = allAppPreferences,
            backupSourcePreferences = listOf(sourceGroup),
        )
        val options = options(appSettings = true, sourceSettings = true)

        restore(backup, options, notifier, preferenceRestorer)

        coVerify(exactly = 1) { preferenceRestorer.restoreApp(otherAppPreferences, null, options) }
        coVerify(exactly = 1) { preferenceRestorer.restoreSource(listOf(sourceGroup)) }
        coVerify(exactly = 1) { preferenceRestorer.restoreSourceTitleFilters(perSourceTitlePreferences) }
        coVerify(exactly = 1) { notifier.showRestoreProgress(any(), 1, 2, false) }
        coVerify(exactly = 1) { notifier.showRestoreProgress(any(), 2, 2, false) }
    }

    @Test
    fun `source settings off does not restore source preferences or per-source title filters`() = runTest {
        val preferenceRestorer = mockk<PreferenceRestorer>(relaxed = true)
        val backup = Backup(
            backupPreferences = allAppPreferences,
            backupSourcePreferences = listOf(sourceGroup),
        )
        val options = options(appSettings = true, sourceSettings = false)

        restore(backup, options, preferenceRestorer = preferenceRestorer)

        coVerify(exactly = 1) { preferenceRestorer.restoreApp(otherAppPreferences, null, options) }
        coVerify(exactly = 0) { preferenceRestorer.restoreSource(any()) }
        coVerify(exactly = 0) { preferenceRestorer.restoreSourceTitleFilters(any()) }
    }

    @Test
    fun `source settings on with no extension preferences still restores per-source title filters`() = runTest {
        val notifier = notifier()
        val store = InMemoryPreferenceStore()
        val preferenceRestorer = realPreferenceRestorer(store)
        val backup = Backup(
            backupPreferences = allAppPreferences,
            backupSourcePreferences = emptyList(),
        )
        val options = options(appSettings = false, sourceSettings = true)

        restore(backup, options, notifier, preferenceRestorer)

        assertEquals(
            setOf(
                TitleFilterPreferences.sourceEnabledKey(42L),
                TitleFilterPreferences.sourceConfigKey(42L),
            ),
            store.getAll().keys,
        )
        coVerify(exactly = 1) { notifier.showRestoreProgress(any(), 1, 1, false) }
    }

    @Test
    fun `both sections on restore per-source title filters once and keep extension source preferences`() = runTest {
        mockkObject(WorkManager.Companion)
        val previousInjekt = Injekt
        try {
            every { WorkManager.getInstance(any()) } returns mockk(relaxed = true)
            val notifier = notifier()
            val store = RecordingPreferenceStore()
            val sharedPreferences = FakeSharedPreferences()
            val context = graphContext(sharedPreferences)
            Injekt = InjektScope(DefaultRegistrar()).apply { addSingleton(context) }
            val preferenceRestorer = realPreferenceRestorer(store, context)
            val backup = Backup(
                backupPreferences = allAppPreferences,
                backupSourcePreferences = listOf(sourceGroup),
            )
            val options = options(appSettings = true, sourceSettings = true)

            restore(backup, options, notifier, preferenceRestorer)

            assertEquals(
                mapOf(
                    TitleFilterPreferences.KEY_PATTERNS to 1,
                    TitleFilterPreferences.sourceConfigKey(42L) to 1,
                    TitleFilterPreferences.sourceEnabledKey(42L) to 1,
                    "some_other_app_preference" to 1,
                ),
                store.writes.toMap(),
            )
            val titleFilters = TitleFilterPreferences(store)
            assertEquals(true, titleFilters.isSourceOverrideEnabled(42L))
            assertEquals(TitleFilterConfig(stripTrailingBrackets = true), titleFilters.sourceConfig(42L))
            assertEquals("[]", store.getString(TitleFilterPreferences.KEY_PATTERNS, "").get())
            assertEquals(true, store.getBoolean("some_other_app_preference", false).get())
            assertEquals(true, sharedPreferences.getBoolean("extension_preference", false))
        } finally {
            Injekt = previousInjekt
            unmockkObject(WorkManager.Companion)
        }
    }
}

private class RecordingPreferenceStore : PreferenceStore {
    private val delegate = InMemoryPreferenceStore()
    val writes = ConcurrentHashMap<String, Int>()

    private fun <T> counting(key: String, preference: Preference<T>): Preference<T> =
        object : Preference<T> by preference {
            override fun set(value: T) {
                writes.merge(key, 1, Int::plus)
                preference.set(value)
            }
        }

    override fun getString(key: String, defaultValue: String): Preference<String> =
        counting(key, delegate.getString(key, defaultValue))

    override fun getLong(key: String, defaultValue: Long): Preference<Long> =
        counting(key, delegate.getLong(key, defaultValue))

    override fun getInt(key: String, defaultValue: Int): Preference<Int> =
        counting(key, delegate.getInt(key, defaultValue))

    override fun getFloat(key: String, defaultValue: Float): Preference<Float> =
        counting(key, delegate.getFloat(key, defaultValue))

    override fun getBoolean(key: String, defaultValue: Boolean): Preference<Boolean> =
        counting(key, delegate.getBoolean(key, defaultValue))

    override fun getStringSet(key: String, defaultValue: Set<String>): Preference<Set<String>> =
        counting(key, delegate.getStringSet(key, defaultValue))

    override fun <T> getObjectFromString(
        key: String,
        defaultValue: T,
        serializer: (T) -> String,
        deserializer: (String) -> T,
    ): Preference<T> = counting(key, delegate.getObjectFromString(key, defaultValue, serializer, deserializer))

    override fun <T> getObjectFromInt(
        key: String,
        defaultValue: T,
        serializer: (T) -> Int,
        deserializer: (Int) -> T,
    ): Preference<T> = counting(key, delegate.getObjectFromInt(key, defaultValue, serializer, deserializer))

    override fun <T> getObjectSetFromStringSet(
        key: String,
        defaultValue: Set<T>,
        serializer: (T) -> String,
        deserializer: (String) -> T?,
    ): Preference<Set<T>> = counting(
        key,
        delegate.getObjectSetFromStringSet(key, defaultValue, serializer, deserializer),
    )

    override fun getAll(): Map<String, *> = delegate.getAll().mapNotNull { (key, value) ->
        val preference = value as? Preference<*>
        if (preference != null && preference.isSet()) key to preference.get() else null
    }.toMap()
}

private fun graphContext(sharedPreferences: SharedPreferences): Context {
    val appGraph = mockk<AppGraph>(relaxed = true)
    every { appGraph.libraryPreferences.autoUpdateInterval.get() } returns 0
    every { appGraph.backupPreferences.backupInterval.get() } returns 0
    val context = mockk<Context>(moreInterfaces = arrayOf(GraphProvider::class))
    every { context.applicationContext } returns context
    every { (context as GraphProvider<AppGraph>).graph } returns appGraph
    every { context.getSharedPreferences(any(), any()) } returns sharedPreferences
    return context
}

private class FakeSharedPreferences : SharedPreferences {
    private val values = ConcurrentHashMap<String, Any>()

    override fun getAll(): MutableMap<String, *> = values.toMutableMap()

    override fun getString(key: String, defValue: String?): String? = values[key] as? String ?: defValue

    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
        (values[key] as? Set<String>)?.toMutableSet() ?: defValues

    override fun getInt(key: String, defValue: Int): Int = values[key] as? Int ?: defValue

    override fun getLong(key: String, defValue: Long): Long = values[key] as? Long ?: defValue

    override fun getFloat(key: String, defValue: Float): Float = values[key] as? Float ?: defValue

    override fun getBoolean(key: String, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue

    override fun contains(key: String): Boolean = values.containsKey(key)

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        override fun putString(key: String, value: String?): SharedPreferences.Editor = apply {
            if (value == null) values.remove(key) else values[key] = value
        }

        override fun putStringSet(key: String, value: MutableSet<String>?): SharedPreferences.Editor = apply {
            if (value == null) values.remove(key) else values[key] = value.toSet()
        }

        override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply { values[key] = value }

        override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply { values[key] = value }

        override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply { values[key] = value }

        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply { values[key] = value }

        override fun remove(key: String): SharedPreferences.Editor = apply { values.remove(key) }

        override fun clear(): SharedPreferences.Editor = apply { values.clear() }

        override fun commit(): Boolean = true

        override fun apply() = Unit
    }

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
}
// KUN <--
