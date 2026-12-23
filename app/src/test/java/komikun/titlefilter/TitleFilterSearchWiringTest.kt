// SPDX-License-Identifier: Apache-2.0
// KUN -->
// **Search-path wiring guards — mostly source-level, not behavioural tests.**
//
// The single-root title filtering contract is: routes carry one-shot flags that filter the initial
// query once (GlobalSearch/BrowseSource init, MigrateSearch init, MangaScreen origins, tracker
// initial query), state holds the visible query without origin flags, and every downstream call
// sends that visible query verbatim. Automatic migration/smart search apply the filter through
// TitleFilterSearch once before SmartSourceSearchEngine's deep normalization. The ViewModels and
// Android navigation entries need a Metro graph/Android runtime, so the source guards below pin the
// call sites and the route/event defaults are constructed directly.
// KUN <--
package komikun.titlefilter

import eu.kanade.tachiyomi.ui.browse.source.SmartSearchConfig
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSearchEvent
import io.kotest.matchers.shouldBe
import mihon.core.navigation.BrowseSourceRoute
import mihon.core.navigation.GlobalSearchRoute
import mihon.core.navigation.MigrateSourceSearchRoute
import mihon.core.navigation.SmartSearchRoute
import mihon.core.navigation.SmartSearchSourceRoute
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import java.io.File

class TitleFilterSearchWiringTest {

    private fun app(path: String): String = File("src/main/java/$path").readText()

    private fun navigation(path: String): String =
        File("../core/navigation/src/main/kotlin/mihon/core/navigation/$path").readText()

    @Test
    fun `search routes keep the one-shot title flags and drop removed state flags`() {
        GlobalSearchRoute("query").titleDerived shouldBe false
        GlobalSearchRoute("query").titleFilterSourceId shouldBe null
        GlobalSearchRoute("query", titleDerived = true).titleDerived shouldBe true
        GlobalSearchRoute("query", titleDerived = true, titleFilterSourceId = 42L).titleFilterSourceId shouldBe 42L
        BrowseSourceRoute(1L, "query").titleDerived shouldBe false
        BrowseSourceRoute(1L, "query", titleDerived = true).titleDerived shouldBe true
        MigrateSourceSearchRoute(1L, 2L, "query").query shouldBe "query"
        BrowseSearchEvent("query").query shouldBe "query"
        SmartSearchRoute("query").origSourceId shouldBe null
        SmartSearchRoute("query", origSourceId = 42L).origSourceId shouldBe 42L
        SmartSearchSourceRoute(9L, "query").origSourceId shouldBe null
        SmartSearchSourceRoute(9L, "query", origSourceId = 42L).origSourceId shouldBe 42L

        val smartConfig = SmartSearchConfig(origTitle = "P [X] Title", origMangaId = 7L, origSourceId = 42L)
        val globalFromSmartSearch = SmartSearchTitleFilter.globalSearchRoute(smartConfig)
        globalFromSmartSearch.searchQuery shouldBe "P [X] Title"
        globalFromSmartSearch.titleDerived shouldBe true
        globalFromSmartSearch.titleFilterSourceId shouldBe 42L
        val globalWithNoSource = SmartSearchTitleFilter.globalSearchRoute(null)
        globalWithNoSource.searchQuery shouldBe ""
        globalWithNoSource.titleDerived shouldBe false
        globalWithNoSource.titleFilterSourceId shouldBe null
        val sourceFromSmartSearch = SmartSearchTitleFilter.sourceSearchRoute(99L, smartConfig)
        sourceFromSmartSearch.sourceId shouldBe 99L
        sourceFromSmartSearch.origTitle shouldBe "P [X] Title"
        sourceFromSmartSearch.origMangaId shouldBe 7L
        sourceFromSmartSearch.origSourceId shouldBe 42L

        val routes = navigation("AppRoutes.kt")
        declarationBlock(routes, "data class GlobalSearchRoute(") shouldContainSource
            """val\s+titleDerived\s*:\s*Boolean\s*=\s*false"""
        declarationBlock(routes, "data class GlobalSearchRoute(") shouldContainSource
            """val\s+titleFilterSourceId\s*:\s*Long\?\s*=\s*null"""
        declarationBlock(routes, "data class BrowseSourceRoute(") shouldContainSource
            """val\s+titleDerived\s*:\s*Boolean\s*=\s*false"""
        declarationBlock(routes, "data class BrowseSourceRoute(") shouldContainSource
            """val\s+smartSearchSourceId\s*:\s*Long\?\s*=\s*null"""
        declarationBlock(routes, "data class MangaRoute(") shouldContainSource
            """val\s+smartSearchSourceId\s*:\s*Long\?\s*=\s*null"""
        declarationBlock(routes, "data class MigrateSourceSearchRoute(") shouldNotContainSource
            """titleDerived"""
    }

    @Test
    fun `app nav graph forwards one-shot title flags`() {
        val graph = app("mihon/core/navigation/AppNavGraph.kt")

        entryBlock(graph, "entry<GlobalSearchRoute>") shouldContainSource
            """titleDerived\s*=\s*route\.titleDerived"""
        entryBlock(graph, "entry<GlobalSearchRoute>") shouldContainSource
            """titleFilterSourceId\s*=\s*route\.titleFilterSourceId"""
        entryBlock(graph, "entry<BrowseSourceRoute>") shouldContainSource
            """titleDerived\s*=\s*route\.titleDerived"""
        entryBlock(graph, "entry<BrowseSourceRoute>") shouldContainSource
            """SmartSearchConfig\(it,\s*route\.smartSearchMangaId,\s*route\.smartSearchSourceId\)"""
        entryBlock(graph, "entry<MangaRoute>") shouldContainSource
            """smartSearchSourceId\s*=\s*route\.smartSearchSourceId"""
        entryBlock(graph, "entry<SmartSearchRoute>") shouldContainSource
            """SmartSearchConfig\(route\.origTitle,\s*route\.origMangaId,\s*route\.origSourceId\)"""
        entryBlock(graph, "entry<SmartSearchSourceRoute>") shouldContainSource
            """SmartSearchConfig\(route\.origTitle,\s*route\.origMangaId,\s*route\.origSourceId\)"""
        val migrateEntry = entryBlock(graph, "entry<MigrateSourceSearchRoute>")
        migrateEntry shouldContainSource
            """MigrateSourceSearchScreen\(route\.currentMangaId,\s*route\.sourceId,\s*route\.query\)"""
        migrateEntry shouldNotContainSource """titleDerived"""
    }

    @Test
    fun `global search screen and view model filter once at init and send the visible query`() {
        val screen = app("eu/kanade/tachiyomi/ui/browse/source/globalsearch/GlobalSearchScreen.kt")
        screen shouldContainSource """titleDerived\s*:\s*Boolean\s*=\s*false"""
        screen shouldContainSource """titleFilterSourceId\s*:\s*Long\?\s*=\s*null"""
        screen shouldContainSource """create\([\s\S]*?titleDerived\s*=\s*titleDerived"""
        screen shouldContainSource """create\([\s\S]*?titleFilterSourceId\s*=\s*titleFilterSourceId"""
        screen shouldContainSource """BrowseSourceRoute\(it\.id,\s*state\.searchQuery\)"""
        screen shouldNotContainSource """BrowseSourceRoute\(it\.id,\s*state\.searchQuery,\s*titleDerived"""
        screen shouldNotContainSource """titleOriginQuery"""
        screen shouldNotContainSource """state\.titleDerived"""

        val viewModel = app("eu/kanade/tachiyomi/ui/browse/source/globalsearch/GlobalSearchViewModel.kt")
        viewModel shouldContainSource """@Assisted\s+titleDerived\s*:\s*Boolean"""
        viewModel shouldContainSource """@Assisted\s+titleFilterSourceId\s*:\s*Long\?"""
        viewModel shouldContainSource """fun\s+create\([\s\S]*?titleDerived\s*:\s*Boolean"""
        viewModel shouldContainSource """fun\s+create\([\s\S]*?titleFilterSourceId\s*:\s*Long\?"""
        viewModel shouldContainSource """titleFilterPreferences\s*:\s*TitleFilterPreferences"""
        viewModel shouldContainSource
            """searchQuery\s*=\s*TitleFilterSearch\.filterSourceQuery\(\s*query\s*=\s*initialQuery,\s*sourceId\s*=\s*titleFilterSourceId,\s*titleDerived\s*=\s*titleDerived,\s*preferences\s*=\s*titleFilterPreferences,\s*\)\s*\?:\s*initialQuery"""
        viewModel shouldNotContainSource """titleFilterPreferences\.filter\("""
        viewModel shouldNotContainSource """titleOriginQuery"""
        viewModel shouldNotContainSource """state\.titleDerived"""
        viewModel shouldNotContainSource """titleFilterPreferences\s*=\s*titleFilterPreferences"""
    }

    @Test
    fun `search view model sends the visible query verbatim to every source`() {
        val search = app("eu/kanade/tachiyomi/ui/browse/source/globalsearch/SearchViewModel.kt")

        declarationBlock(search, "data class State(") shouldNotContainSource """titleDerived"""
        declarationBlock(search, "data class State(") shouldNotContainSource """titleOriginQuery"""
        declarationBlock(search, "abstract class SearchViewModel(") shouldNotContainSource
            """titleFilterPreferences"""
        search shouldNotContainSource """titleDerived"""
        search shouldNotContainSource """titleOriginQuery"""
        search shouldNotContainSource """lastTitleDerived"""
        search shouldNotContainSource """TitleFilterSearch"""
        search shouldNotContainSource """TitleFilterPreferences"""
        search shouldNotContainSource """filterSourceQuery"""

        val updateQuery = functionBody(search, "fun updateSearchQuery(")
        updateQuery shouldContainSource
            """state\.update\s*\{\s*it\.copy\(searchQuery\s*=\s*query\)\s*\}"""
        updateQuery shouldNotContainSource """titleDerived|titleOriginQuery|TitleFilterSearch"""

        val searchBody = functionBody(search, "fun search()")
        searchBody shouldContainSource """val\s+query\s*=\s*state\.value\.searchQuery"""
        searchBody shouldContainSource """val\s+sameQuery\s*=\s*this\.lastQuery\s*==\s*query"""
        searchBody shouldContainSource
            """source\.getSearchManga\(1,\s*query\.sanitize\(\),\s*source\.getFilterList\(\)\)"""
        searchBody shouldNotContainSource
            """filterSourceQuery|titleFilterPreferences|titleDerived|sourceQuery|lastTitleDerived"""
    }

    @Test
    fun `migrate search filters the root query once and forwards it verbatim`() {
        val viewModel = app("eu/kanade/tachiyomi/ui/browse/migration/search/MigrateSearchViewModel.kt")
        viewModel shouldContainSource
            """searchQuery\s*=\s*TitleFilterSearch\.filterSourceQuery\(\s*query\s*=\s*manga\.title,\s*sourceId\s*=\s*manga\.source,\s*titleDerived\s*=\s*true,\s*preferences\s*=\s*titleFilterPreferences,\s*\)\s*\?:\s*manga\.title"""
        viewModel shouldNotContainSource """titleFilterPreferences\.filter\("""
        viewModel shouldNotContainSource """titleDerived\s*:\s*Boolean|state\.titleDerived|titleOriginQuery"""
        viewModel shouldNotContainSource """titleFilterPreferences\s*=\s*titleFilterPreferences"""

        val migrationScreen = app("eu/kanade/tachiyomi/ui/browse/migration/search/MigrateSearchScreen.kt")
        migrationScreen shouldContainSource
            """MigrateSourceSearchRoute\(\s*state\.from!!\.id,\s*it\.id,\s*state\.searchQuery,?\s*\)"""
        migrationScreen shouldNotContainSource """titleDerived"""
        migrationScreen shouldNotContainSource """titleOriginQuery"""

        val sourceScreen = app("eu/kanade/tachiyomi/ui/browse/migration/search/MigrateSourceSearchScreen.kt")
        declarationBlock(sourceScreen, "fun MigrateSourceSearchScreen(") shouldNotContainSource
            """titleDerived"""
        sourceScreen shouldContainSource """create\([\s\S]*?titleDerived\s*=\s*false"""
        sourceScreen shouldNotContainSource """titleDerived\s*=\s*true"""
        sourceScreen shouldContainSource """viewModel\.search\(filters\s*=\s*state\.filters\)"""
        sourceScreen shouldNotContainSource
            """state\.titleDerived|titleDerived\s*=\s*state\.titleDerived"""
    }

    @Test
    fun `browse source view model filters only at init and paging sends the query verbatim`() {
        val viewModel = app("eu/kanade/tachiyomi/ui/browse/source/browse/BrowseSourceViewModel.kt")
        viewModel shouldContainSource """@Assisted\s+private\s+val\s+titleDerived\s*:\s*Boolean"""
        viewModel shouldContainSource """fun\s+create\([\s\S]*?titleDerived\s*:\s*Boolean"""
        viewModel shouldContainSource """titleFilterPreferences\s*:\s*TitleFilterPreferences"""
        declarationBlock(viewModel, "data class State(") shouldNotContainSource """titleDerived"""
        declarationBlock(viewModel, "data class State(") shouldNotContainSource """titleOriginQuery"""
        viewModel shouldContainSource
            """query\s*=\s*TitleFilterSearch\.filterSourceQuery\(\s*query\s*=\s*listing\.query,\s*sourceId\s*=\s*source\.id,\s*titleDerived\s*=\s*titleDerived,\s*preferences\s*=\s*titleFilterPreferences,\s*\)\s*\?:\s*listing\.query"""
        viewModel shouldContainSource """listing\s*=\s*Listing\.Search\(query,"""
        viewModel shouldContainSource """toolbarQuery\s*=\s*query,"""
        viewModel shouldContainSource """state\.map\s*\{\s*it\.source\s+to\s+it\.listing\s*\}"""
        viewModel shouldNotContainSource """Triple\("""
        viewModel shouldNotContainSource """displayedQuery"""
        viewModel shouldContainSource """search\(filters\s*=\s*filters\)"""

        val paging = functionBody(viewModel, "open fun createSourcePagingSource(")
        paging shouldContainSource """return\s+getRemoteManga\(sourceId,\s*query,\s*filters\)"""
        paging shouldNotContainSource
            """filterSourceQuery|filteredQuery|titleDerived|titleFilterPreferences"""

        declarationBlock(viewModel, "fun search(") shouldNotContainSource """titleDerived"""
        val searchBody = functionBody(viewModel, "fun search(")
        searchBody shouldContainSource """val\s+rawQuery\s*=\s*query\s*\?:\s*input\.query"""
        searchBody shouldContainSource """query\s*=\s*rawQuery"""
        searchBody shouldContainSource """toolbarQuery\s*=\s*rawQuery"""
        searchBody shouldNotContainSource """titleDerived|filterSourceQuery|displayedQuery"""
        functionBody(viewModel, "fun setListing(") shouldNotContainSource """titleDerived"""
        functionBody(viewModel, "fun searchGenre(") shouldNotContainSource """titleDerived"""
        functionBody(viewModel, "fun onSavedSearch(") shouldNotContainSource """titleDerived"""

        val screen = app("eu/kanade/tachiyomi/ui/browse/source/browse/BrowseSourceScreen.kt")
        screen shouldContainSource
            """fun\s+BrowseSourceScreen\([\s\S]*?titleDerived\s*:\s*Boolean\s*=\s*false"""
        screen shouldContainSource """create\([\s\S]*?titleDerived\s*=\s*titleDerived"""
        screen shouldContainSource """viewModel\.search\(filters\s*=\s*state\.filters\)"""
        screen shouldContainSource """viewModel\.search\(it\.query\)"""
        screen shouldNotContainSource """state\.titleDerived|it\.titleDerived|titleOriginQuery"""
        screen shouldNotContainSource
            """viewModel\.search\(filters\s*=\s*state\.filters,\s*titleDerived"""
        screen shouldNotContainSource """viewModel\.search\(it\.query,\s*titleDerived"""
        declarationBlock(screen, "data class BrowseSearchEvent(") shouldNotContainSource
            """titleDerived"""

        app("exh/recs/BrowseRecommendsViewModel.kt") shouldContainSource """titleDerived\s*=\s*false"""
        app("exh/md/follows/MangaDexFollowsViewModel.kt") shouldContainSource """titleDerived\s*=\s*false"""
    }

    @Test
    fun `entry title click marks header searches title derived but genre search not`() {
        val manga = app("eu/kanade/tachiyomi/ui/manga/MangaScreen.kt")
        manga shouldContainSource
            """onSearch\s*=\s*\{\s*query,\s*global,\s*titleDerived\s*->[\s\S]*?performSearch\([\s\S]*?titleFilterSourceId\s*=\s*successState\.source\.id[\s\S]*?titleFilterPreferences\s*=\s*context\.appGraph\.titleFilterPreferences[\s\S]*?titleDerived\s*=\s*titleDerived,?\s*\)"""
        manga shouldContainSource
            """private\s+fun\s+performSearch\([\s\S]*?titleFilterSourceId\s*:\s*Long\?,\s*titleFilterPreferences\s*:\s*TitleFilterPreferences,\s*titleDerived\s*:\s*Boolean\s*=\s*false"""

        val perform = functionBody(manga, "private fun performSearch(")
        perform shouldContainSource
            """GlobalSearchRoute\(\s*query,\s*titleDerived\s*=\s*titleDerived,\s*titleFilterSourceId\s*=\s*titleFilterSourceId,?\s*\)"""
        perform shouldContainSource
            """TitleFilterSearch\.filterSourceQuery\([\s\S]*?query\s*=\s*query,\s*sourceId\s*=\s*previous\.sourceId,\s*titleDerived\s*=\s*true,\s*preferences\s*=\s*titleFilterPreferences,\s*\)\s*\?:\s*query"""
        perform shouldContainSource """resultEventBus\.sendResult\(BrowseSearchEvent\(browseQuery\)\)"""
        perform shouldNotContainSource """BrowseSearchEvent\([^)]*titleDerived"""
        perform shouldContainSource
            """BrowseSourceRoute\(previous\.sourceId,\s*query,\s*titleDerived\s*=\s*titleDerived\)"""

        val header = app("eu/kanade/presentation/manga/components/MangaInfoHeader.kt")
        header shouldContainSource """doSearch\(title,\s*true,\s*true\)"""
        header shouldContainSource """doSearch\(author,\s*true,\s*false\)"""
        header shouldContainSource """doSearch\(artist,\s*true,\s*false\)"""
        header shouldContainSource """doSearch\(tagSelected,\s*true,\s*false\)"""
        header shouldContainSource
            """doSearch\(searchSelected,\s*true,\s*searchSelected\s*==\s*title\)"""

        val screen = app("eu/kanade/presentation/manga/MangaScreen.kt")
        screen shouldContainSource """onSearch\s*:\s*\(query:\s*String,\s*global:\s*Boolean,\s*titleDerived:\s*Boolean\)\s*->\s*Unit"""
        screen shouldContainSource """onSearch\(it,\s*false,\s*false\)"""

        val genre = functionBody(manga, "private fun performGenreSearch(")
        genre shouldNotContainSource """titleDerived\s*=\s*true"""
        genre shouldContainSource """titleFilterPreferences\s*=\s*titleFilterPreferences"""
    }

    @Test
    fun `library title search filters only the title query for the entry source`() {
        val header = app("eu/kanade/presentation/manga/components/MangaInfoHeader.kt")
        header shouldContainSource
            """librarySearch\(\s*TitleFilterUi\.librarySearchQuery\(\s*selectedQuery\s*=\s*searchSelected,\s*title\s*=\s*title,\s*sourceId\s*=\s*source\.id,\s*preferences\s*=\s*context\.appGraph\.titleFilterPreferences,\s*\),?\s*\)"""
        header shouldNotContainSource """titleFilterPreferences\.filter\("""
        header shouldContainSource """doSearch\(searchSelected,\s*true,\s*searchSelected\s*==\s*title\)"""

        // The filtered query is forwarded through the event chain verbatim, without filtering again.
        val manga = app("eu/kanade/tachiyomi/ui/manga/MangaScreen.kt")
        val librarySearchLambda = functionBody(manga, "librarySearch = { query ->")
        librarySearchLambda shouldContainSource
            """resultEventBus\.sendResult<TabEvent>\(TabEvent\.Library\(query\s*=\s*query\)\)"""
        librarySearchLambda shouldNotContainSource
            """TitleFilterSearch|titleFilterPreferences|filterSourceQuery|filteredQuery"""

        val home = app("eu/kanade/tachiyomi/ui/home/HomeScreen.kt")
        home shouldContainSource
            """is\s+TabEvent\.Library\s*->\s*\{\s*if\s*\(it\.query\s*!=\s*null\)\s*resultEventBus\.sendResult\(LibrarySearchEvent\(it\.query\)\)"""
        home shouldNotContainSource """LibrarySearchEvent\([^)]*filter"""

        val libraryTab = app("eu/kanade/tachiyomi/ui/library/LibraryTab.kt")
        libraryTab shouldContainSource """ResultEffect<LibrarySearchEvent>\s*\{\s*viewModel\.search\(it\.query\)\s*\}"""

        val libraryViewModel = app("eu/kanade/tachiyomi/ui/library/LibraryViewModel.kt")
        libraryViewModel shouldContainSource
            """fun\s+search\(query:\s*String\?\)\s*\{\s*searchQuery\.update\s*\{\s*query\s*\}\s*\}"""

        val perform = functionBody(manga, "private fun performSearch(")
        perform shouldContainSource """is\s+HomeRoute\s*->"""
        perform shouldContainSource
            """val\s+libraryQuery\s*=\s*if\s*\(titleDerived\)\s*\{\s*TitleFilterSearch\.filterSourceQuery\(\s*query\s*=\s*query,\s*sourceId\s*=\s*titleFilterSourceId,\s*titleDerived\s*=\s*true,\s*preferences\s*=\s*titleFilterPreferences,\s*\)\s*\?:\s*query\s*\}\s*else\s*\{\s*query\s*\}"""
        perform shouldContainSource
            """TitleFilterSearch\.filterSourceQuery\([\s\S]*?sourceId\s*=\s*titleFilterSourceId[\s\S]*?preferences\s*=\s*titleFilterPreferences"""
        perform shouldContainSource """resultEventBus\.sendResult<TabEvent>\(TabEvent\.Library\(query\s*=\s*libraryQuery\)\)"""
        perform shouldNotContainSource """TabEvent\.Library\(query\s*=\s*query\)"""
    }

    @Test
    fun `manga info header copies a filtered title only when it is copyable`() {
        val header = app("eu/kanade/presentation/manga/components/MangaInfoHeader.kt")
        header shouldContainSource
            """val\s+copyableFilteredTitle\s*=\s*TitleFilterUi\.copyableFilteredTitle\(title,\s*filteredTitle\)"""
        header shouldContainSource
            """filteredTitle\s*=\s*TitleFilterUi\.filteredTitle\(\s*title\s*=\s*title,\s*sourceId\s*=\s*source\.id,\s*preferences\s*=\s*context\.appGraph\.titleFilterPreferences,\s*\)"""
        header shouldContainSource
            """if\s*\(tagSelected\s*==\s*title\s*&&\s*copyableFilteredTitle\s*!=\s*null\)"""
        header shouldContainSource """copyToClipboard\(\s*copyableFilteredTitle,\s*copyableFilteredTitle,\s*\)"""
        header shouldContainSource """KMR\.strings\.action_copy_filtered_title"""
    }

    @Test
    fun `related entries and smart search entry points are title derived`() {
        val related = app("eu/kanade/tachiyomi/ui/manga/RelatedMangasScreen.kt")
        related shouldContainSource
            """BrowseSourceRoute\(successState\.source\.id,\s*query,\s*titleDerived\s*=\s*true\)"""
        related shouldContainSource
            """GlobalSearchRoute\(\s*query,\s*titleDerived\s*=\s*true,\s*titleFilterSourceId\s*=\s*successState\.source\.id,?\s*\)"""

        val smartScreen = app("exh/ui/smartsearch/SmartSearchScreen.kt")
        smartScreen shouldContainSource """MangaRoute\([\s\S]*?smartSearchSourceId\s*=\s*smartSearchConfig\.origSourceId"""
        smartScreen shouldContainSource
            """BrowseSourceRoute\([\s\S]*?sourceId\s*=\s*sourceId,[\s\S]*?listingQuery\s*=\s*viewModel\.searchTitle,[\s\S]*?titleDerived\s*=\s*false,[\s\S]*?smartSearchSourceId\s*=\s*smartSearchConfig\.origSourceId"""
        smartScreen shouldNotContainSource """titleDerived\s*=\s*true"""
        smartScreen shouldNotContainSource """listingQuery\s*=\s*smartSearchConfig\.origTitle"""

        val sourcesTab = app("eu/kanade/tachiyomi/ui/browse/source/SourcesTab.kt")
        sourcesTab shouldContainSource
            """navigator\.push\(\s*SmartSearchTitleFilter\.globalSearchRoute\(smartSearchConfig\)\s*\)"""
        sourcesTab shouldContainSource
            """smartSearchConfig\s*!=\s*null\s*->\s*SmartSearchTitleFilter\.sourceSearchRoute\(source\.id,\s*smartSearchConfig\)"""

        val manga = app("eu/kanade/tachiyomi/ui/manga/MangaScreen.kt")
        manga shouldContainSource """SmartSearchRoute\([\s\S]*?origSourceId\s*=\s*manga\.source"""
        manga shouldContainSource
            """SmartSearchSourceRoute\(\s*source\.id,\s*smartSearchConfig\.origTitle,\s*smartSearchConfig\.origMangaId,\s*smartSearchConfig\.origSourceId"""
        manga shouldContainSource """SmartSearchConfig\(it,\s*smartSearchMangaId,\s*smartSearchSourceId\)"""

        val libraryTab = app("eu/kanade/tachiyomi/ui/library/LibraryTab.kt")
        libraryTab shouldContainSource
            """SmartSearchConfig\(\s*manga\.title,\s*manga\.id,[\s\S]*?manga\.source,[\s\S]*?\)"""
        libraryTab shouldContainSource
            """SmartSearchRoute\(\s*smartSearchConfig\.origTitle,\s*smartSearchConfig\.origMangaId,[\s\S]*?smartSearchConfig\.origSourceId,[\s\S]*?\)"""

        app("eu/kanade/tachiyomi/ui/browse/source/browse/BrowseSourceScreen.kt") shouldContainSource
            """smartSearchSourceId\s*=\s*smartSearchConfig\?\.origSourceId"""
        app("exh/recs/BrowseRecommendsScreen.kt") shouldContainSource """origSourceId\s*=\s*manga\.source"""
        app("exh/recs/RecommendsScreen.kt") shouldContainSource """origSourceId\s*=\s*manga\.source"""
    }

    @Test
    fun `smart search and migration filter before deep search normalization`() {
        val engine = app("mihon/feature/migration/list/search/SmartSourceSearchEngine.kt")
        engine shouldContainSource
            """private\s+val\s+titleFilter\s*:\s*\(sourceId:\s*Long,\s*title:\s*String\)\s*->\s*String\s*=\s*\{\s*_,\s*title\s*->\s*title\s*\}"""
        functionBody(engine, "suspend fun regularSearch(").shouldContainSource(
            """val\s+filteredTitle\s*=\s*titleFilter\(source\.id,\s*title\)[\s\S]*?""" +
                """regularSearch\(makeSearchAction\(source\),\s*filteredTitle,\s*altTitles\)""",
        )
        val deep = functionBody(engine, "suspend fun deepSearch(")
        deep.shouldContainSource(
            """val\s+filteredTitle\s*=\s*titleFilter\(source\.id,\s*title\)[\s\S]*?""" +
                """deepSearch\(makeSearchAction\(source\),\s*filteredTitle,\s*altTitles\)""",
        )
        (deep.indexOf("titleFilter(source.id, title)") < deep.indexOf("deepSearch(makeSearchAction")) shouldBe true

        val migration = app("mihon/feature/migration/list/MigrationListViewModel.kt")
        migration shouldContainSource """titleFilterPreferences\s*:\s*TitleFilterPreferences"""
        migration shouldContainSource
            """titleFilter\s*=\s*\{\s*sourceId,\s*title\s*->\s*TitleFilterSearch\.filterSourceQuery\(\s*query\s*=\s*title,\s*sourceId\s*=\s*sourceId,\s*titleDerived\s*=\s*true,\s*preferences\s*=\s*titleFilterPreferences,\s*\)\s*\?:\s*title\s*\}"""
        migration shouldNotContainSource """titleFilterPreferences\.filter\("""

        val smart = app("exh/ui/smartsearch/SmartSearchViewModel.kt")
        smart shouldContainSource """titleFilterPreferences\s*:\s*TitleFilterPreferences"""
        smart shouldContainSource
            """val\s+searchTitle:\s*String\s*=\s*TitleFilterSearch\.filterSourceQuery\(\s*query\s*=\s*config\.origTitle,\s*sourceId\s*=\s*config\.origSourceId,\s*titleDerived\s*=\s*true,\s*preferences\s*=\s*titleFilterPreferences,\s*\)\s*\?:\s*config\.origTitle"""
        smart shouldContainSource """titleFilter\s*=\s*\{\s*_,\s*_\s*->\s*searchTitle\s*\}"""
        smart shouldNotContainSource """titleFilterPreferences\.filter\("""
    }

    private fun declarationBlock(source: String, marker: String): String {
        val start = source.indexOf(marker)
        check(start >= 0) { "missing declaration: $marker" }
        val open = source.indexOf('(', start)
        check(open > start) { "no parameter list for: $marker" }
        return balanced(source, open)
    }

    private fun entryBlock(source: String, marker: String): String {
        val start = source.indexOf(marker)
        check(start >= 0) { "missing entry: $marker" }
        val open = source.indexOf('{', start)
        check(open > start) { "no block for: $marker" }
        return balanced(source, open)
    }

    private fun functionBody(source: String, signature: String): String {
        val start = source.indexOf(signature)
        check(start >= 0) { "missing call site: $signature" }
        val open = source.indexOf('{', start)
        check(open > start) { "no block for: $signature" }
        return balanced(source, open)
    }

    private fun balanced(source: String, open: Int): String {
        val openChar = source[open]
        val closeChar = when (openChar) {
            '(' -> ')'
            '{' -> '}'
            else -> error("unexpected opening character: $openChar")
        }
        var depth = 0
        for (i in open until source.length) {
            when (source[i]) {
                openChar -> depth++
                closeChar -> {
                    depth--
                    if (depth == 0) return source.substring(open, i + 1)
                }
            }
        }
        error("unterminated block starting at $open")
    }
}

private infix fun String.shouldContainSource(pattern: String) {
    if (!Regex(pattern).containsMatchIn(this)) {
        fail("expected the source to contain /$pattern/")
    }
}

private infix fun String.shouldNotContainSource(pattern: String) {
    if (Regex(pattern).containsMatchIn(this)) {
        fail("expected the source not to contain /$pattern/")
    }
}
