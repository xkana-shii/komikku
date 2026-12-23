package mihon.feature.migration.list

import android.util.Log
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SManga
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import komikun.titlefilter.TitleFilterConfig
import komikun.titlefilter.TitleFilterPattern
import komikun.titlefilter.TitleFilterPatternType
import komikun.titlefilter.TitleFilterPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import mihon.domain.migration.usecases.MigrateMangaUseCase
import mihon.domain.source.interactor.UpdateMangaFromRemote
import mihon.feature.migration.list.models.MigratingManga
import mihon.feature.migration.list.models.MigratingManga.SearchResult
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference
import tachiyomi.domain.chapter.interactor.GetChapterSummaryByMangaId
import tachiyomi.domain.chapter.model.ChapterSummary
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.seconds

class MigrationListViewModelTest {

    // Like an extension calling TODO()
    private val error = NotImplementedError("extension")

    private val current = Manga.create().copy(id = 1L, source = CURRENT_SOURCE_ID, url = "/current", ogTitle = TITLE)
    private val target = Manga.create().copy(id = 2L, source = TARGET_SOURCE_ID, url = "/target", ogTitle = TITLE)

    private val currentSource = source(CURRENT_SOURCE_ID)
    private val targetSource = source(TARGET_SOURCE_ID)

    private val sourcePreferences = mockk<SourcePreferences> {
        every { enabledLanguages } returns InMemoryPreference("languages", null, setOf("en"))
        every { migrationSources } returns InMemoryPreference("sources", null, listOf(TARGET_SOURCE_ID))
        every { migrationHideUnmatched } returns InMemoryPreference("hide_unmatched", null, false)
        every { migrationHideWithoutUpdates } returns InMemoryPreference("hide_without_updates", null, false)
        every { migrationPrioritizeByChapters } returns InMemoryPreference("by_chapters", null, false)
        every { migrationDeepSearchMode } returns InMemoryPreference("deep_search", null, false)
    }
    private val sourceManager = mockk<SourceManager> {
        coEvery { getOrStub(CURRENT_SOURCE_ID) } returns currentSource
        coEvery { getOrStub(TARGET_SOURCE_ID) } returns targetSource
        coEvery { get(TARGET_SOURCE_ID) } returns targetSource
    }
    private val getManga = mockk<GetManga> {
        coEvery { await(current.id) } returns current
        coEvery { await(target.id) } returns target
    }
    private val getChapterSummaryByMangaId = mockk<GetChapterSummaryByMangaId> {
        coEvery { await(any()) } returns ChapterSummary(chapterCount = 0, latestChapterNumber = null)
    }
    private val networkToLocalManga = mockk<NetworkToLocalManga> {
        coEvery { this@mockk(any<Manga>(), any()) } returns target
    }

    // Fails the way an extension's Error does: UpdateMangaFromRemote returns it as the failure
    private val updateMangaFromRemote = mockk<UpdateMangaFromRemote> {
        coEvery { this@mockk(any<Manga>(), any(), any(), any(), any(), any()) } returns Result.failure(error)
        coEvery { this@mockk(any<Source>(), any(), any(), any(), any(), any(), any()) } returns Result.failure(error)
    }

    private lateinit var previousInjekt: InjektScope

    @BeforeEach
    fun setUp() {
        // viewModelScope runs on the main dispatcher
        Dispatchers.setMain(UnconfinedTestDispatcher())
        // Naming a title's source reads the source preferences from Injekt
        previousInjekt = Injekt
        Injekt = InjektScope(DefaultRegistrar()).apply {
            addSingleton(sourcePreferences)
            // KNS --> the fork's source names read the flag setting
            addSingleton(UiPreferences(InMemoryPreferenceStore()))
            // KNS <--
        }
        // XLog isn't set up in unit tests, so logging a source's Error falls back to android.util.Log
        mockkStatic(Log::class)
        every { Log.getStackTraceString(any()) } returns ""
        every { Log.println(any(), any(), any()) } returns 0
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(Log::class)
        Injekt = previousInjekt
        Dispatchers.resetMain()
    }

    @Test
    fun `a search that throws an Error counts as not found and is logged`() = runBlocking<Unit> {
        coEvery { targetSource.getSearchManga(any(), any(), any()) } throws error

        val migrating = migratingManga(screenModel())

        withTimeout(10.seconds) { migrating.searchResult.first { it != SearchResult.Searching } } shouldBe
            SearchResult.NotFound
        verify { Log.println(Log.ERROR, any(), match { it.startsWith("Migration search failed in ") }) }
    }

    @Test
    fun `a match whose chapters and cover fail with an Error is still found`() = runBlocking<Unit> {
        coEvery { targetSource.getSearchManga(any(), any(), any()) } returns MangasPage(
            listOf(
                SManga.create().apply {
                    url = target.url
                    title = TITLE
                },
            ),
            hasNextPage = false,
        )

        val migrating = migratingManga(screenModel())

        withTimeout(10.seconds) { migrating.searchResult.first { it != SearchResult.Searching } }
            .shouldBeInstanceOf<SearchResult.Success>()
            .manga.id shouldBe target.id
        // The match has no cover, so its details are fetched too
        coVerify { updateMangaFromRemote(target, true, false, true, any(), any()) }
    }

    @Test
    fun `a title picked by hand whose chapters fail with an Error shows as not found`() = runBlocking<Unit> {
        val model = screenModel(runManually = true)
        val migrating = migratingManga(model)
        val missingChapters = CompletableDeferred<Unit>()

        model.useMangaForMigration(current.id, target.id) { missingChapters.complete(Unit) }

        // Called after the result is set
        withTimeout(10.seconds) { missingChapters.await() }
        migrating.searchResult.value shouldBe SearchResult.NotFound
    }

    // KUN -->
    @Test
    fun `a CancellationException from an extension's migration does not end the migration`() =
        runBlocking<Unit> {
            val extensionCancellation = CancellationException("extension timeout")
            val migrateManga = mockk<MigrateMangaUseCase> {
                coEvery { this@mockk(any(), any(), any(), any(), any()) } throws extensionCancellation
            }
            val model = screenModel(runManually = true, migrateManga = migrateManga)
            val migrating = migratingManga(model)
            migrating.searchResult.value = SearchResult.Success(
                manga = target,
                chapterCount = 0,
                latestChapter = null,
                source = "Source $TARGET_SOURCE_ID",
            )

            model.migrateMangas()

            // The failed item is skipped and the migration still navigates back
            withTimeout(10.seconds) { model.navigateBackEvent.first() }
            coVerify { migrateManga(current, target, true, any(), any()) }
            withTimeout(10.seconds) { model.state.first { it.dialog == null } }
        }

    @Test
    fun `a CancellationException from an extension's migration does not abort the remaining titles`() =
        runBlocking<Unit> {
            val second = Manga.create().copy(
                id = 3L,
                source = CURRENT_SOURCE_ID,
                url = "/second",
                ogTitle = TITLE,
            )
            coEvery { getManga.await(second.id) } returns second
            val seen = CopyOnWriteArrayList<Long>()
            val migrateManga = mockk<MigrateMangaUseCase> {
                coEvery { this@mockk(any(), any(), any(), any(), any()) } coAnswers {
                    val currentId = firstArg<Manga>().id
                    seen += currentId
                    if (currentId == current.id) throw CancellationException("extension timeout")
                }
            }
            val model = screenModel(
                runManually = true,
                migrateManga = migrateManga,
                mangaIds = listOf(current.id, second.id),
            )
            val items = withTimeout(10.seconds) {
                model.state.first { it.items.size == 2 }.items
            }
            items.forEach {
                it.searchResult.value = SearchResult.Success(
                    manga = target,
                    chapterCount = 0,
                    latestChapter = null,
                    source = "Source $TARGET_SOURCE_ID",
                )
            }

            model.migrateMangas()

            withTimeout(10.seconds) { model.navigateBackEvent.first() }
            seen shouldBe listOf(current.id, second.id)
        }

    @Test
    fun `cancelling the migration stops it without navigating back`() = runBlocking<Unit> {
        val started = CompletableDeferred<Unit>()
        val migrateManga = mockk<MigrateMangaUseCase> {
            coEvery { this@mockk(any(), any(), any(), any(), any()) } coAnswers {
                started.complete(Unit)
                delay(Long.MAX_VALUE)
                error("unreachable")
            }
        }
        val model = screenModel(runManually = true, migrateManga = migrateManga)
        val migrating = migratingManga(model)
        migrating.searchResult.value = SearchResult.Success(
            manga = target,
            chapterCount = 0,
            latestChapter = null,
            source = "Source $TARGET_SOURCE_ID",
        )

        model.migrateMangas()
        withTimeout(10.seconds) { started.await() }
        model.cancelMigrate()

        shouldThrow<TimeoutCancellationException> {
            withTimeout(500) { model.navigateBackEvent.first() }
        }
        withTimeout(10.seconds) { model.state.first { it.dialog == null } }
    }

    @Test
    fun `a CancellationException while updating a match's cover does not abort the migration`() = runBlocking<Unit> {
        coEvery { targetSource.getSearchManga(any(), any(), any()) } returns MangasPage(
            listOf(
                SManga.create().apply {
                    url = target.url
                    title = TITLE
                },
            ),
            hasNextPage = false,
        )
        coEvery {
            updateMangaFromRemote(any<Manga>(), any(), any(), any(), any(), any())
        } returns Result.failure(CancellationException("extension cover timeout"))

        val migrating = migratingManga(screenModel())

        withTimeout(10.seconds) { migrating.searchResult.first { it != SearchResult.Searching } }
            .shouldBeInstanceOf<SearchResult.Success>()
            .manga.id shouldBe target.id
    }

    @Test
    fun `a search that throws a CancellationException while active counts as not found`() = runBlocking<Unit> {
        coEvery { targetSource.getSearchManga(any(), any(), any()) } throws
            CancellationException("extension search timeout")

        val migrating = migratingManga(screenModel())

        withTimeout(10.seconds) { migrating.searchResult.first { it != SearchResult.Searching } } shouldBe
            SearchResult.NotFound
    }

    @Test
    fun `cancelling a search's chapter fetch propagates cancellation instead of keeping the title`() =
        runBlocking<Unit> {
            coEvery { targetSource.getSearchManga(any(), any(), any()) } returns MangasPage(
                listOf(
                    SManga.create().apply {
                        url = target.url
                        title = TITLE
                    },
                ),
                hasNextPage = false,
            )
            val started = CompletableDeferred<Unit>()
            coEvery {
                updateMangaFromRemote(any<Manga>(), any(), any(), any(), any(), any())
            } coAnswers {
                started.complete(Unit)
                delay(Long.MAX_VALUE)
                error("unreachable")
            }

            val migrating = migratingManga(screenModel())
            withTimeout(10.seconds) { started.await() }
            val searchJob = migrating.searchingJob!!
            searchJob.cancel()
            searchJob.join()

            // A swallowed cancellation would have gone on to read the matched title's chapters
            coVerify(exactly = 0) { getChapterSummaryByMangaId.await(target.id) }
        }

    @Test
    fun `a title picked by hand whose chapters fail with a CancellationException shows as not found`() =
        runBlocking<Unit> {
            coEvery {
                updateMangaFromRemote(any<Source>(), any(), any(), any(), any(), any(), any())
            } returns Result.failure(CancellationException("extension timeout"))
            val model = screenModel(runManually = true)
            val migrating = migratingManga(model)
            val missingChapters = CompletableDeferred<Unit>()

            model.useMangaForMigration(current.id, target.id) { missingChapters.complete(Unit) }

            withTimeout(10.seconds) { missingChapters.await() }
            migrating.searchResult.value shouldBe SearchResult.NotFound
        }
    // KUN <--

    // KUN -->
    @Test
    fun `automatic migration searches each target source with its filtered title`() = runBlocking<Unit> {
        val titleFilterPreferences = TitleFilterPreferences(InMemoryPreferenceStore())
        titleFilterPreferences.setGlobalConfig(
            TitleFilterConfig(
                stripLeadingBrackets = true,
                patterns = listOf(TitleFilterPattern(TitleFilterPatternType.PREFIX, "P")),
            ),
        )
        titleFilterPreferences.setSourceConfig(
            TARGET_SOURCE_ID,
            TitleFilterConfig(
                patterns = listOf(TitleFilterPattern(TitleFilterPatternType.SUFFIX, " Title")),
            ),
        )
        titleFilterPreferences.setSourceOverrideEnabled(TARGET_SOURCE_ID, true)

        val seen = ConcurrentHashMap<Long, String>()
        coEvery { targetSource.getSearchManga(any(), any(), any()) } answers {
            seen[TARGET_SOURCE_ID] = secondArg<String>()
            MangasPage(emptyList(), false)
        }
        val fallbackSource = source(FALLBACK_TARGET_SOURCE_ID)
        coEvery { fallbackSource.getSearchManga(any(), any(), any()) } answers {
            seen[FALLBACK_TARGET_SOURCE_ID] = secondArg<String>()
            MangasPage(emptyList(), false)
        }
        every { sourcePreferences.migrationSources } returns
            InMemoryPreference("sources", null, listOf(TARGET_SOURCE_ID, FALLBACK_TARGET_SOURCE_ID))
        coEvery { sourceManager.get(FALLBACK_TARGET_SOURCE_ID) } returns fallbackSource
        coEvery { getManga.await(current.id) } returns current.copy(ogTitle = "P [X] Title")

        val migrating = migratingManga(screenModel(titleFilterPreferences = titleFilterPreferences))
        withTimeout(10.seconds) { migrating.searchResult.first { it != SearchResult.Searching } } shouldBe
            SearchResult.NotFound

        // The override strips the suffix from the raw title; the fallback strips once with the global rules
        // (a second global pass would turn "[X] Title" into "Title").
        seen[TARGET_SOURCE_ID] shouldBe "P [X]"
        seen[FALLBACK_TARGET_SOURCE_ID] shouldBe "[X] Title"
    }

    @Test
    fun `deep migration search filters the title once before normalization and appends the extra query`() =
        runBlocking<Unit> {
            val titleFilterPreferences = TitleFilterPreferences(InMemoryPreferenceStore())
            titleFilterPreferences.setGlobalConfig(TitleFilterConfig(stripLeadingBrackets = true))
            titleFilterPreferences.setSourceConfig(
                TARGET_SOURCE_ID,
                TitleFilterConfig(
                    patterns = listOf(TitleFilterPattern(TitleFilterPatternType.PREFIX, "Noise ")),
                ),
            )
            titleFilterPreferences.setSourceOverrideEnabled(TARGET_SOURCE_ID, true)
            every { sourcePreferences.migrationDeepSearchMode } returns
                InMemoryPreference("deep_search", null, true)

            val seen = CopyOnWriteArrayList<String>()
            coEvery { targetSource.getSearchManga(any(), any(), any()) } answers {
                seen += secondArg<String>()
                MangasPage(emptyList(), false)
            }
            coEvery { getManga.await(current.id) } returns current.copy(ogTitle = "Noise Target Title")

            val migrating = migratingManga(
                screenModel(
                    titleFilterPreferences = titleFilterPreferences,
                    extraSearchQuery = "extra",
                ),
            )
            withTimeout(10.0.seconds) { migrating.searchResult.first { it != SearchResult.Searching } } shouldBe
                SearchResult.NotFound

            // The source override strips "Noise " before deep normalization lowercases the title;
            // the extra query is appended, and no query still carries the raw prefix.
            seen.contains("target title extra") shouldBe true
            seen.contains("target extra") shouldBe true
            seen.none { it.contains("Noise") || it.contains("noise") } shouldBe true
        }
    // KUN <--

    private fun screenModel(
        runManually: Boolean = false,
        // KUN -->
        titleFilterPreferences: TitleFilterPreferences = TitleFilterPreferences(InMemoryPreferenceStore()),
        extraSearchQuery: String? = null,
        migrateManga: MigrateMangaUseCase = mockk(),
        mangaIds: Collection<Long> = listOf(current.id),
        // KUN <--
    ) = MigrationListViewModel(
        mangaIds = mangaIds,
        extraSearchQuery = extraSearchQuery,
        runManually = runManually,
        preferences = sourcePreferences,
        sourceManager = sourceManager,
        getManga = getManga,
        networkToLocalManga = networkToLocalManga,
        getChapterSummaryByMangaId = getChapterSummaryByMangaId,
        migrateManga = migrateManga,
        updateMangaFromRemote = updateMangaFromRemote,
        // KUN -->
        titleFilterPreferences = titleFilterPreferences,
        // KUN <--
    )

    private suspend fun migratingManga(model: MigrationListViewModel): MigratingManga = withTimeout(10.seconds) {
        model.state.first { it.items.isNotEmpty() }.items.single()
    }

    private fun source(id: Long) = mockk<Source> {
        every { this@mockk.id } returns id
        every { name } returns "Source $id"
        every { lang } returns "en"
        every { language } returns "en"
        every { getFilterList() } returns FilterList()
    }

    private companion object {
        const val CURRENT_SOURCE_ID = 10L
        const val TARGET_SOURCE_ID = 20L
        // KUN -->
        const val FALLBACK_TARGET_SOURCE_ID = 30L
        // KUN <--
        const val TITLE = "Some title"
    }
}
