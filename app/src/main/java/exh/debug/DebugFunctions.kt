package exh.debug

import android.app.Application
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.library.LibraryUpdateWorker
import eu.kanade.tachiyomi.data.sync.SyncDataJob
import eu.kanade.tachiyomi.source.AndroidSourceManager
import eu.kanade.tachiyomi.util.system.workManager
import exh.eh.EHentaiUpdateWorker
import exh.metadata.metadata.EHentaiSearchMetadata
import exh.metadata.metadata.raiseMetadata
import exh.metadata.metadata.syMetadata
import exh.metadata.metadata.toMemoMetadata
import exh.metadata.metadata.withSyMetadata
import exh.source.EH_SOURCE_ID
import exh.source.EXH_SOURCE_ID
import exh.source.NHENTAI_SOURCE_ID
import exh.source.nHentaiSourceIds
import exh.util.ThrottleManager
import exh.util.jobScheduler
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.protobuf.schema.ProtoBufSchemaGenerator
import mihon.app.di.appGraph
import mihon.core.migration.Migration
import mihon.core.migration.MigrationContext
import mihon.core.migration.MigrationJobFactory
import mihon.core.migration.MigrationStrategyFactory
import mihon.core.migration.Migrator
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.domain.manga.interactor.GetAllManga
import tachiyomi.domain.manga.interactor.GetExhFavoriteMangaWithMetadata
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import java.util.UUID

@Suppress("unused")
object DebugFunctions {
    private val app: Application by injectLazy()
    private val sourceManager: SourceManager by injectLazy()
    private val updateMangaFromRemote: UpdateMangaFromRemote by injectLazy()
    private val getFavorites: GetFavorites by injectLazy()
    private val mangaRepository: MangaRepository by injectLazy()
    private val getExhFavoriteMangaWithMetadata: GetExhFavoriteMangaWithMetadata by injectLazy()
    private val getAllManga: GetAllManga by injectLazy()
    private val migrations: Set<Migration> by injectLazy()

    fun forceUpgradeMigration(): Boolean {
        val migrationContext = MigrationContext(dryrun = false, previousVersion = 1)
        val migrationJobFactory = MigrationJobFactory(migrationContext, Migrator.scope)
        val migrationStrategyFactory = MigrationStrategyFactory(migrationJobFactory) {}
        val strategy = migrationStrategyFactory.create(1, BuildConfig.VERSION_CODE)
        return runBlocking { strategy(migrations.toList()).await() }
    }

    fun forceSetupJobs(): Boolean {
        val migrationContext = MigrationContext(dryrun = false, previousVersion = 0)
        val migrationJobFactory = MigrationJobFactory(migrationContext, Migrator.scope)
        val migrationStrategyFactory = MigrationStrategyFactory(migrationJobFactory) {}
        val strategy = migrationStrategyFactory.create(0, BuildConfig.VERSION_CODE)
        return runBlocking { strategy(migrations.toList()).await() }
    }

    fun resetAgedFlagInExhManga() {
        runBlocking {
            val updates = getExhFavoriteMangaWithMetadata.await().mapNotNull { manga ->
                val meta = manga.memo.syMetadata()?.raiseMetadata(EHentaiSearchMetadata::class) ?: return@mapNotNull null
                // remove age flag
                meta.aged = false
                // KUN -->
                // Merge to keep other namespaces in the memo instead of replacing it.
                MangaUpdate(manga.id) { memo = manga.memo.withSyMetadata(meta.toMemoMetadata()) }
                // KUN <--
            }
            mangaRepository.updateAll(updates)
        }
    }
    private val throttleManager = ThrottleManager()

    fun getDelegatedSourceList(): String = AndroidSourceManager.currentDelegatedSources.map {
        // KMK -->
        // The fork's DelegatedSource keeps its ids and whether it is a factory; show both plus the delegate class
        it.value.sourceName + " : " + it.value.sourceIds + " : " + it.value.newSourceClass.simpleName
        // KMK <--
    }.joinToString(separator = "\n")

    fun resetEHGalleriesForUpdater() {
        throttleManager.resetThrottle()
        runBlocking {
            val allManga = getExhFavoriteMangaWithMetadata.await()

            val eh = sourceManager.getOrStub(EH_SOURCE_ID)
            val ex = sourceManager.getOrStub(EXH_SOURCE_ID)

            allManga.forEach { manga ->
                throttleManager.throttle()

                updateMangaFromRemote(
                    source = when (manga.source) {
                        EH_SOURCE_ID -> eh
                        EXH_SOURCE_ID -> ex
                        else -> return@forEach
                    },
                    manga = manga,
                    // KUN --> upstream 27cee4dfc3 renamed the flag
                    updateDetails = true,
                    // KUN <--
                    // KMK -->
                    manualFetch = true,
                    // KMK <--
                )
            }
        }
    }

    fun getEHMangaListWithAgedFlagInfo(): String {
        return runBlocking {
            val result = getExhFavoriteMangaWithMetadata.await().mapNotNull { manga ->
                val meta = manga.memo.syMetadata()?.raiseMetadata(EHentaiSearchMetadata::class)
                // KMK -->
                meta?.let { "Aged: ${meta.aged}\t-\tTitle: ${manga.title}" }
            }
            listOf("Count: ${result.size}") + result
            // KMK <--
        }.joinToString(",\n")
    }

    fun countAgedFlagInExhManga(): Int {
        return runBlocking {
            getExhFavoriteMangaWithMetadata.await()
                .count { manga ->
                    val meta = manga.memo.syMetadata()?.raiseMetadata(EHentaiSearchMetadata::class)
                        ?: return@count false
                    meta.aged
                }
        }
    }

    fun addAllMangaInDatabaseToLibrary() {
        runBlocking { app.appGraph.debugRepository.addAllMangaToLibrary() }
    }

    fun countMangaInDatabaseInLibrary() = runBlocking { getFavorites.await().size }

    fun countMangaInDatabaseNotInLibrary() = runBlocking { getAllManga.await() }.count { !it.favorite }

    fun countMangaInDatabase() = runBlocking { getAllManga.await() }.size

    fun countMetadataInDatabase() = runBlocking { getAllManga.await().count { it.memo.syMetadata() != null } }

    fun countMangaInLibraryWithMissingMetadata() = runBlocking {
        getAllManga.await().count {
            it.favorite && it.memo.syMetadata() == null
        }
    }

    fun healEhFavoritesAlternatives(): String {
        val deleted = runBlocking { app.appGraph.favoritesEntryRepository.healAlternatives() }
        return "Deleted $deleted corrupted alternative rows"
    }

    fun clearSavedSearches() = runBlocking { app.appGraph.savedSearchRepository.deleteAll() }

    // These are synchronous debug entry points; sources are loaded when debugging from the app.
    fun listAllSources() = runBlocking {
        sourceManager.getAll().joinToString("\n") {
            "${it.id}: ${it.name} (${it.lang.uppercase()})"
        }
    }

    fun listAllSourcesClassName() = runBlocking {
        sourceManager.getAll().joinToString("\n") {
            "${it::class.qualifiedName}: ${it.name} (${it.lang.uppercase()})"
        }
    }

    fun listVisibleSources() = runBlocking {
        sourceManager.getVisibleSources().joinToString("\n") {
            "${it.id}: ${it.name} (${it.lang.uppercase()})"
        }
    }

    fun listAllHttpSources() = runBlocking {
        sourceManager.getOnlineSources().joinToString("\n") {
            "${it.id}: ${it.name} (${it.lang.uppercase()})"
        }
    }
    fun listVisibleHttpSources() = runBlocking {
        sourceManager.getVisibleOnlineSources().joinToString("\n") {
            "${it.id}: ${it.name} (${it.lang.uppercase()})"
        }
    }

    fun convertAllEhentaiGalleriesToExhentai() = convertSources(EH_SOURCE_ID, EXH_SOURCE_ID)

    fun convertAllExhentaiGalleriesToEhentai() = convertSources(EXH_SOURCE_ID, EH_SOURCE_ID)

    fun testLaunchEhentaiBackgroundUpdater() {
        EHentaiUpdateWorker.launchBackgroundTest(app)
    }

    fun rescheduleEhentaiBackgroundUpdater() {
        EHentaiUpdateWorker.scheduleBackground(app)
    }

    fun listScheduledJobs() = app.jobScheduler.allPendingJobs.joinToString(",\n") { j ->
        val info = j.extras.getString("EXTRA_WORK_SPEC_ID")?.let {
            app.workManager.getWorkInfoById(UUID.fromString(it)).get()
        }

        if (info != null) {
            """
            {
                id: ${info.id},
                isPeriodic: ${j.extras.getBoolean("EXTRA_IS_PERIODIC")},
                state: ${info.state.name},
                tags: [
                    ${info.tags.joinToString(separator = ",\n                    ")}
                ],
            }
            """.trimIndent()
        } else {
            """
            {
                info: ${j.id},
                isPeriodic: ${j.isPeriodic},
                isPersisted: ${j.isPersisted},
                intervalMillis: ${j.intervalMillis},
            }
            """.trimIndent()
        }
    }

    fun cancelAllScheduledJobs() = app.jobScheduler.cancelAll()

    private fun convertSources(from: Long, to: Long) {
        runBlocking {
            app.appGraph.sourceMigrationRepository.migrateSource(to, from)
        }
    }

    /*fun copyEHentaiSavedSearchesToExhentai() {
        runBlocking {
            val source = sourceManager.get(EH_SOURCE_ID) as? CatalogueSource ?: return@runBlocking
            val newSource = sourceManager.get(EXH_SOURCE_ID) as? CatalogueSource ?: return@runBlocking
            val savedSearches = prefs.savedSearches().get().mapNotNull {
                try {
                    val id = it.substringBefore(':').toLong()
                    if (id != source.id) return@mapNotNull null
                    Json.decodeFromString<JsonSavedSearch>(it.substringAfter(':'))
                } catch (t: RuntimeException) {
                    // Load failed
                    xLogE("Failed to load saved search!", t)
                    t.printStackTrace()
                    null
                }
            }.toMutableList()
            savedSearches += prefs.savedSearches().get().mapNotNull {
                try {
                    val id = it.substringBefore(':').toLong()
                    if (id != newSource.id) return@mapNotNull null
                    Json.decodeFromString<JsonSavedSearch>(it.substringAfter(':'))
                } catch (t: RuntimeException) {
                    // Load failed
                    xLogE("Failed to load saved search!", t)
                    t.printStackTrace()
                    null
                }
            }.filterNot { newSavedSearch -> savedSearches.any { it.name == newSavedSearch.name } }

            val otherSerialized = prefs.savedSearches().get().filter {
                !it.startsWith("${newSource.id}:")
            }
            val newSerialized = savedSearches.map {
                "${newSource.id}:" + Json.encodeToString(it)
            }
            prefs.savedSearches().set((otherSerialized + newSerialized).toSet())
        }
    }

    fun copyExhentaiSavedSearchesToEHentai() {
        runBlocking {
            val source = sourceManager.get(EXH_SOURCE_ID) as? CatalogueSource ?: return@runBlocking
            val newSource = sourceManager.get(EH_SOURCE_ID) as? CatalogueSource ?: return@runBlocking
            val savedSearches = prefs.savedSearches().get().mapNotNull {
                try {
                    val id = it.substringBefore(':').toLong()
                    if (id != source.id) return@mapNotNull null
                    Json.decodeFromString<JsonSavedSearch>(it.substringAfter(':'))
                } catch (t: RuntimeException) {
                    // Load failed
                    xLogE("Failed to load saved search!", t)
                    t.printStackTrace()
                    null
                }
            }.toMutableList()
            savedSearches += prefs.savedSearches().get().mapNotNull {
                try {
                    val id = it.substringBefore(':').toLong()
                    if (id != newSource.id) return@mapNotNull null
                    Json.decodeFromString<JsonSavedSearch>(it.substringAfter(':'))
                } catch (t: RuntimeException) {
                    // Load failed
                    xLogE("Failed to load saved search!", t)
                    t.printStackTrace()
                    null
                }
            }.filterNot { newSavedSearch -> savedSearches.any { it.name == newSavedSearch.name } }

            val otherSerialized = prefs.savedSearches().get().filter {
                !it.startsWith("${newSource.id}:")
            }
            val newSerialized = savedSearches.map {
                "${newSource.id}:" + Json.encodeToString(it)
            }
            prefs.savedSearches().set((otherSerialized + newSerialized).toSet())
        }
    }*/

    fun fixReaderViewerBackupBug() {
        runBlocking { app.appGraph.debugRepository.fixReaderViewerBackupBug() }
    }

    fun resetReaderViewerForAllManga() {
        runBlocking { app.appGraph.debugRepository.resetReaderViewerForAllManga() }
    }

    fun migrateLangNhentaiToMultiLangSource() {
        val sources = nHentaiSourceIds - NHENTAI_SOURCE_ID

        runBlocking { app.appGraph.debugRepository.migrateAllNhentaiToOtherLang(NHENTAI_SOURCE_ID, sources) }
    }

    fun exportProtobufScheme() = ProtoBufSchemaGenerator.generateSchemaText(Backup.serializer().descriptor)

    fun killSyncJobs() {
        val context = Injekt.get<Application>()
        SyncDataJob.stop(context)
    }

    fun killLibraryJobs() {
        val context = Injekt.get<Application>()
        runBlocking { LibraryUpdateWorker.stop(context) }
    }
}
