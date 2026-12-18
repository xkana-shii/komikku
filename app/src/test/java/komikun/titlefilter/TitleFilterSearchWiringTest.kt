// SPDX-License-Identifier: Apache-2.0
// KUN -->
// **Search-path wiring guards — mostly source-level, not behavioural tests.**
//
// The pure query rule is exercised behaviourally in `domain` (`TitleFilterSearchTest`), and the
// smart-search engine's filter ordering is behavioural in `SmartSourceSearchEngineTitleFilterTest`.
// The ViewModels and the Android navigation entries need a Metro graph/Android runtime, so what no
// JVM test here can prove is that they still pass `titleDerived` around; the source guards pin the
// call sites instead, and the route/event defaults are constructed directly below.
// KUN <--
package komikun.titlefilter

import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSearchEvent
import io.kotest.matchers.shouldBe
import mihon.core.navigation.BrowseSourceRoute
import mihon.core.navigation.GlobalSearchRoute
import mihon.core.navigation.MigrateSourceSearchRoute
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import java.io.File

class TitleFilterSearchWiringTest {

    private fun app(path: String): String = File("src/main/java/$path").readText()

    private fun navigation(path: String): String =
        File("../core/navigation/src/main/kotlin/mihon/core/navigation/$path").readText()

    @Test
    fun `search routes and events default titleDerived to false`() {
        GlobalSearchRoute("query").titleDerived shouldBe false
        GlobalSearchRoute("query", titleDerived = true).titleDerived shouldBe true
        BrowseSourceRoute(1L, "query").titleDerived shouldBe false
        BrowseSourceRoute(1L, "query", titleDerived = true).titleDerived shouldBe true
        MigrateSourceSearchRoute(1L, 2L, "query").titleDerived shouldBe false
        MigrateSourceSearchRoute(1L, 2L, "query", titleDerived = true).titleDerived shouldBe true
        BrowseSearchEvent("query").titleDerived shouldBe false
        BrowseSearchEvent("query", titleDerived = true).titleDerived shouldBe true

        val routes = navigation("AppRoutes.kt")
        declarationBlock(routes, "data class GlobalSearchRoute(") shouldContainSource
            """val\s+titleDerived\s*:\s*Boolean\s*=\s*false"""
        declarationBlock(routes, "data class BrowseSourceRoute(") shouldContainSource
            """val\s+titleDerived\s*:\s*Boolean\s*=\s*false"""
        declarationBlock(routes, "data class MigrateSourceSearchRoute(") shouldContainSource
            """val\s+titleDerived\s*:\s*Boolean\s*=\s*false"""
    }

    @Test
    fun `app nav graph forwards titleDerived to the search screens`() {
        val graph = app("mihon/core/navigation/AppNavGraph.kt")

        entryBlock(graph, "entry<GlobalSearchRoute>") shouldContainSource
            """titleDerived\s*=\s*route\.titleDerived"""
        entryBlock(graph, "entry<BrowseSourceRoute>") shouldContainSource
            """titleDerived\s*=\s*route\.titleDerived"""
        entryBlock(graph, "entry<MigrateSourceSearchRoute>") shouldContainSource
            """titleDerived\s*=\s*route\.titleDerived"""
    }

    @Test
    fun `global search screen and view model wire titleDerived`() {
        val screen = app("eu/kanade/tachiyomi/ui/browse/source/globalsearch/GlobalSearchScreen.kt")
        screen shouldContainSource """titleDerived\s*:\s*Boolean\s*=\s*false"""
        screen shouldContainSource """create\([\s\S]*?titleDerived\s*=\s*titleDerived"""
        screen shouldContainSource """BrowseSourceRoute\([\s\S]*?titleDerived\s*=\s*state\.titleDerived"""

        val viewModel = app("eu/kanade/tachiyomi/ui/browse/source/globalsearch/GlobalSearchViewModel.kt")
        viewModel shouldContainSource """@Assisted\s+titleDerived\s*:\s*Boolean"""
        viewModel shouldContainSource """initialState\s*=\s*State\([\s\S]*?titleDerived\s*=\s*titleDerived"""
        viewModel shouldContainSource """fun\s+create\([\s\S]*?titleDerived\s*:\s*Boolean"""
        viewModel shouldContainSource """titleFilterPreferences\s*:\s*TitleFilterPreferences"""
        viewModel shouldContainSource """titleFilterPreferences\s*=\s*titleFilterPreferences"""
    }

    @Test
    fun `search view model filters per source only for title derived queries`() {
        val search = app("eu/kanade/tachiyomi/ui/browse/source/globalsearch/SearchViewModel.kt")

        declarationBlock(search, "data class State(") shouldContainSource
            """val\s+titleDerived\s*:\s*Boolean\s*=\s*false"""
        search shouldContainSource """titleFilterPreferences\s*:\s*TitleFilterPreferences"""

        val updateQuery = functionBody(search, "fun updateSearchQuery(")
        updateQuery shouldContainSource
            """searchQuery\s*=\s*query,\s*titleDerived\s*=\s*TitleFilterSearch\.titleDerivedAfterQueryEdit\("""
        updateQuery shouldContainSource
            """currentQuery\s*=\s*it\.searchQuery,\s*newQuery\s*=\s*query,\s*currentTitleDerived\s*=\s*it\.titleDerived"""
        updateQuery shouldNotContainSource """titleDerived\s*=\s*false"""

        val searchBody = functionBody(search, "fun search()")
        searchBody shouldContainSource """val\s+titleDerived\s*=\s*state\.value\.titleDerived"""
        searchBody shouldContainSource """lastTitleDerived\s*==\s*titleDerived"""
        searchBody.shouldContainSource(
            """TitleFilterSearch\.filterSourceQuery\([\s\S]*?sourceId\s*=\s*source\.id[\s\S]*?""" +
                """titleDerived\s*=\s*titleDerived[\s\S]*?preferences\s*=\s*titleFilterPreferences""",
        )
        searchBody shouldContainSource
            """source\.getSearchManga\(1,\s*sourceQuery\.sanitize\(\),\s*source\.getFilterList\(\)\)"""
        searchBody shouldNotContainSource """source\.getSearchManga\(1,\s*query\.sanitize\(\)"""
    }

    @Test
    fun `migrate search starts title derived and forwards it`() {
        val viewModel = app("eu/kanade/tachiyomi/ui/browse/migration/search/MigrateSearchViewModel.kt")
        viewModel shouldContainSource """initialState\s*=\s*State\(\s*titleDerived\s*=\s*true\s*\)"""
        viewModel shouldContainSource """titleFilterPreferences\s*=\s*titleFilterPreferences"""

        app("eu/kanade/tachiyomi/ui/browse/migration/search/MigrateSearchScreen.kt") shouldContainSource
            """MigrateSourceSearchRoute\([\s\S]*?titleDerived\s*=\s*state\.titleDerived"""

        val sourceScreen = app("eu/kanade/tachiyomi/ui/browse/migration/search/MigrateSourceSearchScreen.kt")
        sourceScreen shouldContainSource
            """fun\s+MigrateSourceSearchScreen\([\s\S]*?titleDerived\s*:\s*Boolean\s*=\s*false"""
        sourceScreen shouldContainSource """create\([\s\S]*?titleDerived\s*=\s*titleDerived"""
        sourceScreen shouldContainSource
            """viewModel\.search\(filters\s*=\s*state\.filters,\s*titleDerived\s*=\s*state\.titleDerived\)"""
    }

    @Test
    fun `browse source view model filters only title derived listing queries`() {
        val viewModel = app("eu/kanade/tachiyomi/ui/browse/source/browse/BrowseSourceViewModel.kt")
        viewModel shouldContainSource """@Assisted\s+private\s+val\s+titleDerived\s*:\s*Boolean"""
        viewModel shouldContainSource """fun\s+create\([\s\S]*?titleDerived\s*:\s*Boolean"""
        viewModel shouldContainSource """titleFilterPreferences\s*:\s*TitleFilterPreferences"""
        viewModel shouldContainSource """fun\s+search\([\s\S]*?titleDerived\s*:\s*Boolean\s*=\s*false"""
        viewModel shouldContainSource """Triple\(it\.source,\s*it\.listing,\s*it\.titleDerived\)"""

        val paging = functionBody(viewModel, "open fun createSourcePagingSource(")
        paging.shouldContainSource(
            """TitleFilterSearch\.filterSourceQuery\([\s\S]*?sourceId\s*=\s*source\.id[\s\S]*?""" +
                """titleDerived\s*=\s*state\.value\.titleDerived[\s\S]*?preferences\s*=\s*titleFilterPreferences""",
        )
        paging shouldContainSource """getRemoteManga\(sourceId,\s*filteredQuery,\s*filters\)"""
        paging shouldNotContainSource """getRemoteManga\(sourceId,\s*query,\s*filters\)"""

        functionBody(viewModel, "fun search(") shouldContainSource """titleDerived\s*=\s*titleDerived"""
        functionBody(viewModel, "fun setListing(") shouldContainSource """titleDerived\s*=\s*false"""
        functionBody(viewModel, "fun searchGenre(") shouldContainSource """titleDerived\s*=\s*false"""
        functionBody(viewModel, "fun onSavedSearch(") shouldContainSource """titleDerived\s*=\s*false"""

        viewModel shouldContainSource
            """search\(filters\s*=\s*filters,\s*titleDerived\s*=\s*state\.value\.titleDerived\)"""

        val screen = app("eu/kanade/tachiyomi/ui/browse/source/browse/BrowseSourceScreen.kt")
        screen shouldContainSource
            """fun\s+BrowseSourceScreen\([\s\S]*?titleDerived\s*:\s*Boolean\s*=\s*false"""
        screen shouldContainSource """create\([\s\S]*?titleDerived\s*=\s*titleDerived"""
        screen shouldContainSource """viewModel\.search\(it\.query,\s*titleDerived\s*=\s*it\.titleDerived\)"""
        screen shouldContainSource
            """viewModel\.search\(filters\s*=\s*state\.filters,\s*titleDerived\s*=\s*state\.titleDerived\)"""
        screen shouldContainSource
            """data\s+class\s+BrowseSearchEvent\([\s\S]*?val\s+titleDerived\s*:\s*Boolean\s*=\s*false"""

        app("exh/recs/BrowseRecommendsViewModel.kt") shouldContainSource """titleDerived\s*=\s*false"""
        app("exh/md/follows/MangaDexFollowsViewModel.kt") shouldContainSource """titleDerived\s*=\s*false"""
    }

    @Test
    fun `entry title click marks header searches title derived but genre search not`() {
        val manga = app("eu/kanade/tachiyomi/ui/manga/MangaScreen.kt")
        manga shouldContainSource
            """onSearch\s*=\s*\{\s*query,\s*global,\s*titleDerived\s*->[\s\S]*?performSearch\([\s\S]*?titleDerived\s*=\s*titleDerived\s*\)"""
        manga shouldContainSource
            """private\s+fun\s+performSearch\([\s\S]*?titleDerived\s*:\s*Boolean\s*=\s*false"""

        val perform = functionBody(manga, "private fun performSearch(")
        perform shouldContainSource """GlobalSearchRoute\(query,\s*titleDerived\s*=\s*titleDerived\)"""
        perform shouldContainSource """BrowseSearchEvent\(query,\s*titleDerived\s*=\s*titleDerived\)"""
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
    }

    @Test
    fun `manga info header copies a filtered title only when it is copyable`() {
        val header = app("eu/kanade/presentation/manga/components/MangaInfoHeader.kt")
        header shouldContainSource
            """val\s+copyableFilteredTitle\s*=\s*TitleFilterUi\.copyableFilteredTitle\(title,\s*filteredTitle\)"""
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
        related shouldContainSource """GlobalSearchRoute\(query,\s*titleDerived\s*=\s*true\)"""

        app("exh/ui/smartsearch/SmartSearchScreen.kt") shouldContainSource
            """BrowseSourceRoute\([\s\S]*?listingQuery\s*=\s*smartSearchConfig\.origTitle[\s\S]*?titleDerived\s*=\s*true"""
        app("eu/kanade/tachiyomi/ui/browse/source/SourcesTab.kt") shouldContainSource
            """GlobalSearchRoute\([\s\S]*?titleDerived\s*=\s*smartSearchConfig\s*!=\s*null"""
    }

    @Test
    fun `smart search and migration filter before deep search normalization`() {
        val engine = app("mihon/feature/migration/list/search/SmartSourceSearchEngine.kt")
        engine shouldContainSource
            """private\s+val\s+titleFilter\s*:\s*\(sourceId:\s*Long,\s*title:\s*String\)\s*->\s*String\s*=\s*\{\s*_,\s*title\s*->\s*title\s*\}"""
        functionBody(engine, "suspend fun regularSearch(").shouldContainSource(
            """val\s+filteredTitle\s*=\s*titleFilter\(source\.id,\s*title\)[\s\S]*?""" +
                """regularSearch\(makeSearchAction\(source\),\s*filteredTitle\)""",
        )
        val deep = functionBody(engine, "suspend fun deepSearch(")
        deep.shouldContainSource(
            """val\s+filteredTitle\s*=\s*titleFilter\(source\.id,\s*title\)[\s\S]*?""" +
                """deepSearch\(makeSearchAction\(source\),\s*filteredTitle\)""",
        )
        (deep.indexOf("titleFilter(source.id, title)") < deep.indexOf("deepSearch(makeSearchAction")) shouldBe true

        val migration = app("mihon/feature/migration/list/MigrationListViewModel.kt")
        migration shouldContainSource """titleFilterPreferences\s*:\s*TitleFilterPreferences"""
        migration shouldContainSource
            """titleFilter\s*=\s*\{\s*sourceId,\s*title\s*->\s*titleFilterPreferences\.filter\(title,\s*sourceId\)\s*\}"""

        val smart = app("exh/ui/smartsearch/SmartSearchViewModel.kt")
        smart shouldContainSource """titleFilterPreferences\s*:\s*TitleFilterPreferences"""
        smart shouldContainSource
            """titleFilter\s*=\s*\{\s*sourceId,\s*title\s*->\s*titleFilterPreferences\.filter\(title,\s*sourceId\)\s*\}"""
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
