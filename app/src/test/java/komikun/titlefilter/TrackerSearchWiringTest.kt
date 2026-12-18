// SPDX-License-Identifier: Apache-2.0
// KUN -->
package komikun.titlefilter

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import java.io.File

/**
 * Static wiring guards for tracker title filtering: the entry source id travels through the route
 * and ViewModel factory, and the tracker search applies [TrackerSearchQueryFilter] before
 * sanitizing or calling the tracker.
 */
class TrackerSearchWiringTest {

    private fun app(path: String): String = File("src/main/java/$path").readText()

    @Test
    fun `tracker search route carries the source id into the view model`() {
        val source = app("eu/kanade/tachiyomi/ui/manga/track/TrackInfoDialog.kt")

        source shouldContainSource """@Serializable\s+data class TrackerSearchRoute\("""
        val route = declarationBlock(source, "data class TrackerSearchRoute(")
        route shouldContainSource """val\s+sourceId\s*:\s*Long\?\s*=\s*null"""
        val routeCallMarker = source.indexOf("TrackerSearchRoute(")
        (routeCallMarker >= 0) shouldBe true
        val routeCall = balanced(source, routeCallMarker + "TrackerSearchRoute".length)
        routeCall shouldContainSource """sourceId\s*=\s*sourceId"""

        source shouldContainSource
            """fun\s+TrackerSearchScreen\([\s\S]*?sourceId\s*:\s*Long\?\s*=\s*null"""
        source shouldContainSource
            """fun\s+TrackerSearchScreen\([\s\S]*?create\([\s\S]*?sourceId\s*=\s*sourceId"""

        val viewModel = declarationBlock(source, "class TrackerSearchViewModel(")
        viewModel shouldContainSource """@Assisted\s+private\s+val\s+sourceId\s*:\s*Long\?"""
        viewModel shouldContainSource """titleFilterPreferences\s*:\s*TitleFilterPreferences"""
        source shouldContainSource
            """fun\s+create\(\s*mangaId:\s*Long,\s*currentUrl:\s*String\?,\s*initialQuery:\s*String,\s*trackerId:\s*Long,[\s\S]*?sourceId:\s*Long\?,[\s\S]*?\):\s*TrackerSearchViewModel"""

        val entry = source.substring(source.indexOf("entry<TrackerSearchRoute>"))
        entry shouldContainSource """TrackerSearchScreen\([\s\S]*?route\.sourceId"""
    }

    @Test
    fun `tracker search filters before sanitizing and searching`() {
        val source = app("eu/kanade/tachiyomi/ui/manga/track/TrackInfoDialog.kt")
        val search = functionBody(source, "fun trackingSearch(")

        val filter = search.indexOf("TrackerSearchQueryFilter.filter(query, titleFilterPreferences, sourceId)")
        val trackerSearch = search.indexOf("tracker.search(")
        (filter >= 0) shouldBe true
        (trackerSearch >= 0) shouldBe true
        (filter < trackerSearch) shouldBe true
        search shouldContainSource """tracker\.search\(filteredQuery\.sanitize\(\)\)"""
        search shouldNotContainSource """tracker\.search\(query\.sanitize\(\)\)"""
    }

    private fun declarationBlock(source: String, marker: String): String {
        val start = source.indexOf(marker)
        if (start < 0) fail("missing declaration: $marker")
        val open = source.indexOf('(', start)
        if (open < 0) fail("no parameter list for: $marker")
        return balanced(source, open)
    }

    private fun functionBody(source: String, signature: String): String {
        val start = source.indexOf(signature)
        if (start < 0) fail("missing call site: $signature")
        val open = source.indexOf('{', start)
        if (open < 0) fail("no block for: $signature")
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

    private infix fun Boolean.shouldBe(expected: Boolean) {
        if (this != expected) {
            fail("expected $expected but was $this")
        }
    }
}
// KUN <--
