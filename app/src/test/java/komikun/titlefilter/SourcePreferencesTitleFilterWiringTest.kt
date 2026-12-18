// SPDX-License-Identifier: Apache-2.0
// KUN -->
// **Source-settings title-filter wiring guards and pure UI-state tests.**
//
// The reactive title-filter flows are exercised behaviourally in `domain`
// (`TitleFilterPreferencesTest`); the visible section state and the EH shortcut gate are tested
// behaviourally here, while source-level guards pin the Compose call sites and the removed
// standalone overrides surface that no JVM test composes.
// KUN <--
package komikun.titlefilter

import exh.source.EH_SOURCE_ID
import exh.source.EXH_SOURCE_ID
import io.kotest.matchers.shouldBe
import komikun.titlefilter.ui.SourcePreferencesUiPolicy
import komikun.titlefilter.ui.TitleFilterSourceSectionState
import mihon.core.navigation.SourcePreferencesRoute
import mihon.core.navigation.TitleFilterPatternsRoute
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import java.io.File

class SourcePreferencesTitleFilterWiringTest {

    private fun app(path: String): String = File("src/main/java/$path").readText()

    private fun resource(path: String): String = File("../i18n-kmk/src/commonMain/moko-resources/$path").readText()

    @Test
    fun `title filter routes keep their source id defaults`() {
        TitleFilterPatternsRoute().sourceId shouldBe null
        TitleFilterPatternsRoute(sourceId = 42L).sourceId shouldBe 42L
        SourcePreferencesRoute(7L).sourceId shouldBe 7L
    }

    @Test
    fun `eh settings shortcut is gated on the hentai feature while title filter section is unconditional`() {
        SourcePreferencesUiPolicy.showEhSettings(EH_SOURCE_ID, isHentaiEnabled = false) shouldBe false
        SourcePreferencesUiPolicy.showEhSettings(EXH_SOURCE_ID, isHentaiEnabled = false) shouldBe false
        SourcePreferencesUiPolicy.showEhSettings(EH_SOURCE_ID, isHentaiEnabled = true) shouldBe true
        SourcePreferencesUiPolicy.showEhSettings(EXH_SOURCE_ID, isHentaiEnabled = true) shouldBe true
        SourcePreferencesUiPolicy.showEhSettings(7L, isHentaiEnabled = true) shouldBe false
        SourcePreferencesUiPolicy.showEhSettings(7L, isHentaiEnabled = false) shouldBe false

        val policy = app("komikun/titlefilter/ui/SourcePreferencesUiPolicy.kt")
        policy shouldContainSource """sourceId\s+in\s+eHentaiSourceIds\s*&&\s*isHentaiEnabled"""

        val screen = app("eu/kanade/tachiyomi/ui/browse/extension/details/SourcePreferencesScreen.kt")
        screen shouldNotContainSource """eHentaiSourceIds"""
        screen shouldContainSource """appGraph\.titleFilterPreferences"""
        screen shouldContainSource
            """isHentaiEnabled\s*=\s*remember\(context\)\s*\{\s*context\.appGraph\.exhPreferences\.isHentaiEnabled\.get\(\)\s*\}"""
        screen shouldContainSource """import\s+komikun\.titlefilter\.ui\.SourcePreferencesUiPolicy"""
        screen shouldContainSource """import\s+eu\.kanade\.presentation\.more\.settings\.screen\.SettingsEhScreen"""
        screen shouldContainSource """import\s+komikun\.titlefilter\.ui\.TitleFilterSourceSection"""
        screen shouldContainSource """import\s+mihon\.core\.navigation\.TitleFilterPatternsRoute"""

        val screenBody = blockAfter(screen, "fun SourcePreferencesScreen(")
        screenBody shouldNotContainSource """if\s*\(sourceId in eHentaiSourceIds\)"""
        val ehBlock = blockAfter(
            screenBody,
            "if (SourcePreferencesUiPolicy.showEhSettings(sourceId, isHentaiEnabled))",
        )
        ehBlock shouldContainSource """SYMR\.strings\.pref_category_eh"""
        ehBlock shouldContainSource """navigator\.push\(SettingsEhScreen\)"""

        val lazyBlock = blockAfter(screenBody, "ScrollbarLazyColumn(contentPadding = contentPadding)")
        val ehItemIndex = lazyBlock.indexOf("item(key = \"eh-settings\")")
        val titleItemIndex = lazyBlock.indexOf("item(key = \"title-filter\")")
        (ehItemIndex in 0 until titleItemIndex) shouldBe true
        // The EH shortcut sits inside its conditional block; the title-filter item is a direct
        // child of the lazy column, so no ConfigurableSource/stub/empty-preferences gate wraps it.
        depthAt(lazyBlock, ehItemIndex) shouldBe 2
        depthAt(lazyBlock, titleItemIndex) shouldBe 1

        val titleBlock = blockAfter(lazyBlock, "item(key = \"title-filter\")")
        titleBlock shouldContainSource
            """TitleFilterSourceSection\(\s*sourceId\s*=\s*sourceId,\s*preferences\s*=\s*preferences,\s*onOpenPatterns\s*=\s*\{\s*navigator\.push\(TitleFilterPatternsRoute\(sourceId\s*=\s*sourceId\)\)\s*\},?\s*\)"""
        titleBlock shouldContainSource """TitleFilterPatternsRoute\(sourceId\s*=\s*sourceId\)"""
        titleBlock shouldNotContainSource """sourcePreferences|ConfigurableSource|preferenceScreen|isHentaiEnabled|items\(items\)"""
        (lazyBlock.indexOf("items(items)") in 0 until lazyBlock.indexOf("TitleFilterSourceSection(")) shouldBe true
    }

    @Test
    fun `source override section shows its controls only when enabled`() {
        val config = TitleFilterConfig(
            stripLeadingBrackets = true,
            stripTrailingBrackets = true,
            patterns = listOf(
                TitleFilterPattern(TitleFilterPatternType.PREFIX, "a"),
                TitleFilterPattern(TitleFilterPatternType.SUFFIX, "b"),
            ),
        )
        val enabled = TitleFilterSourceSectionState(overrideEnabled = true, config = config)
        enabled.showOverrideControls shouldBe true
        enabled.showGlobalFallback shouldBe false
        enabled.leadingBracketsChecked shouldBe true
        enabled.trailingBracketsChecked shouldBe true
        enabled.patternCount shouldBe 2

        val disabled = TitleFilterSourceSectionState(overrideEnabled = false, config = config)
        disabled.showOverrideControls shouldBe false
        disabled.showGlobalFallback shouldBe true
        disabled.leadingBracketsChecked shouldBe false
        disabled.trailingBracketsChecked shouldBe false

        val section = app("komikun/titlefilter/ui/TitleFilterSourceSection.kt")
        section shouldContainSource
            """val\s+state\s*=\s*TitleFilterSourceSectionState\(overrideEnabled\s*=\s*enabled,\s*config\s*=\s*config\)"""
        val controls = blockAfter(section, "if (state.showOverrideControls)")
        controls shouldContainSource """checked\s*=\s*state\.leadingBracketsChecked"""
        controls shouldContainSource """checked\s*=\s*state\.trailingBracketsChecked"""
        controls shouldContainSource """state\.patternCount"""
        controls shouldContainSource """KMR\.strings\.pref_title_filter_strip_leading_brackets"""
        controls shouldContainSource """KMR\.strings\.pref_title_filter_strip_trailing_brackets"""
        controls shouldContainSource """KMR\.strings\.title_filter_source_patterns"""
        controls shouldContainSource """onPreferenceClick\s*=\s*onOpenPatterns"""
        (Regex("SwitchPreferenceWidget").findAll(controls).count() == 2) shouldBe true
        (Regex("TextPreferenceWidget").findAll(controls).count() == 1) shouldBe true
        controls shouldNotContainSource """title_filter_source_using_global"""

        val fallback = elseBlockAfter(section, "if (state.showOverrideControls)")
        fallback shouldContainSource """KMR\.strings\.title_filter_source_using_global"""
        fallback shouldNotContainSource
            """SwitchPreferenceWidget|pref_title_filter_strip_leading_brackets|pref_title_filter_strip_trailing_brackets|title_filter_source_patterns|onPreferenceClick"""
    }

    @Test
    fun `title filter source section is reactive and renders all source rows`() {
        val section = app("komikun/titlefilter/ui/TitleFilterSourceSection.kt")

        section shouldContainSource
            """fun\s+TitleFilterSourceSection\(\s*sourceId\s*:\s*Long,\s*preferences\s*:\s*TitleFilterPreferences,\s*onOpenPatterns\s*:\s*\(\)\s*->\s*Unit"""
        section shouldContainSource
            """preferences\.sourceOverrideEnabledChanges\(sourceId\)[\s\S]*?\.collectAsState\(initial\s*=\s*preferences\.isSourceOverrideEnabled\(sourceId\)\)"""
        section shouldContainSource
            """preferences\.sourceConfigChanges\(sourceId\)[\s\S]*?\.collectAsState\(initial\s*=\s*preferences\.sourceConfig\(sourceId\)\)"""
        section shouldNotContainSource """mutableStateOf"""
        section shouldContainSource """preferences\.setSourceOverrideEnabled\(sourceId,\s*newValue\)"""
        section shouldContainSource
            """preferences\.setSourceConfig\(\s*sourceId,\s*config\.copy\(stripLeadingBrackets\s*=\s*newValue\),?\s*\)"""
        section shouldContainSource
            """preferences\.setSourceConfig\(\s*sourceId,\s*config\.copy\(stripTrailingBrackets\s*=\s*newValue\),?\s*\)"""
        section shouldContainSource """KMR\.strings\.pref_title_filter_title"""
        section shouldContainSource """KMR\.strings\.title_filter_source_override_enabled"""
        section shouldContainSource """KMR\.strings\.pref_title_filter_strip_leading_brackets"""
        section shouldContainSource """KMR\.strings\.pref_title_filter_strip_trailing_brackets"""
        section shouldContainSource """KMR\.strings\.title_filter_source_patterns"""
        section shouldContainSource """KMR\.strings\.title_filter_source_patterns_summary"""
        section shouldContainSource """onPreferenceClick\s*=\s*onOpenPatterns"""
        section shouldContainSource """KMR\.strings\.title_filter_source_using_global"""
    }

    @Test
    fun `standalone source overrides screen and route are removed`() {
        val routes = app("mihon/core/navigation/KunRoutes.kt")
        routes shouldNotContainSource """TitleFilterSourceOverridesRoute"""
        routes shouldContainSource
            """data class TitleFilterPatternsRoute\(val sourceId\s*:\s*Long\?\s*=\s*null\)\s*:\s*NavKey"""

        val graph = app("mihon/core/navigation/AppNavGraph.kt")
        graph shouldNotContainSource """TitleFilterSourceOverrides"""
        graph shouldContainSource
            """entry<TitleFilterPatternsRoute>\s*\{\s*route\s*->\s*TitleFilterPatternsScreen\(sourceId\s*=\s*route\.sourceId\)\s*\}"""

        File("src/main/java/komikun/titlefilter/ui/TitleFilterSourceOverridesScreen.kt").exists() shouldBe false

        val forbidden = listOf(
            "TitleFilterSourceOverrides",
            "pref_title_filter_source_overrides",
            "title_filter_source_overrides_",
        )
        File("src/main/java").walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val text = file.readText()
                forbidden.forEach { token ->
                    if (text.contains(token)) {
                        fail("${file.path} still references removed $token")
                    }
                }
            }
    }

    @Test
    fun `browse settings keeps global title filter and drops standalone overrides shortcut`() {
        val settings = app("eu/kanade/presentation/more/settings/screen/SettingsBrowseScreen.kt")

        settings shouldNotContainSource """TitleFilterSourceOverridesRoute"""
        settings shouldNotContainSource """pref_title_filter_source_overrides"""
        settings shouldContainSource """titleFilterPreferences\.globalConfigChanges\(\)"""
        settings shouldContainSource """TitleFilterPatternsRoute\(sourceId\s*=\s*null\)"""
        settings shouldContainSource """KMR\.strings\.pref_title_filter_title"""
        settings shouldContainSource """KMR\.strings\.pref_title_filter_patterns"""
    }

    @Test
    fun `i18n locales drop standalone overrides strings and keep title filter strings`() {
        val removedKeys = listOf(
            "pref_title_filter_source_overrides",
            "pref_title_filter_source_overrides_summary",
            "title_filter_source_overrides_title",
            "title_filter_source_overrides_search",
            "title_filter_source_overrides_empty",
        )
        val retainedKeys = listOf(
            "pref_title_filter_title",
            "pref_title_filter_strip_leading_brackets",
            "pref_title_filter_strip_trailing_brackets",
            "pref_title_filter_patterns",
            "title_filter_source_override_enabled",
            "title_filter_source_override_enabled_summary",
            "title_filter_source_using_global",
            "title_filter_source_patterns",
            "title_filter_source_patterns_summary",
        )
        listOf("base", "ja", "zh-rCN", "zh-rTW").forEach { locale ->
            val xml = resource("$locale/strings.xml")
            removedKeys.forEach { key ->
                xml shouldNotContainSource "name\\s*=\\s*\"$key\""
            }
            retainedKeys.forEach { key ->
                xml shouldContainSource "name\\s*=\\s*\"$key\""
            }
        }
    }

    @Test
    fun `extension details gear opens source preferences for every source`() {
        val details = app("eu/kanade/presentation/browse/ExtensionDetailsScreen.kt")

        details shouldNotContainSource """ConfigurableSource"""
        details shouldNotContainSource """isConfigurableSource"""
        val sourceRow = blockAfter(details, "private fun SourceSwitchPreference(")
        sourceRow shouldContainSource
            """IconButton\(onClick\s*=\s*\{\s*onClickSourcePreferences\(source\.source\.id\)\s*\}\)"""
        sourceRow shouldContainSource """MaterialSymbols\.Rounded\.Settings"""
    }

    @Test
    fun `browse source settings click always opens source preferences`() {
        val screen = app("eu/kanade/tachiyomi/ui/browse/source/browse/BrowseSourceScreen.kt")

        screen shouldNotContainSource """isHentaiEnabled"""
        screen shouldNotContainSource """isConfigurableSource"""
        screen shouldNotContainSource """ConfigurableSource"""
        screen shouldNotContainSource """SettingsEhScreen"""
        screen shouldContainSource
            """onSettingsClick\s*=\s*\{\s*navigator\.push\(SourcePreferencesRoute\(sourceId\)\)\s*\}"""
    }

    @Test
    fun `source feed settings click always opens source preferences`() {
        val screen = app("eu/kanade/tachiyomi/ui/browse/source/feed/SourceFeedScreen.kt")

        screen shouldNotContainSource """isHentaiEnabled"""
        screen shouldNotContainSource """isConfigurableSource"""
        screen shouldNotContainSource """ConfigurableSource"""
        screen shouldNotContainSource """SettingsEhScreen"""
        screen shouldContainSource
            """onSourceSettingClick\s*=\s*\{\s*navigator\.push\(SourcePreferencesRoute\(source\.id\)\)\s*\}"""
    }

    @Test
    fun `manga source settings click always opens source preferences`() {
        val manga = app("eu/kanade/tachiyomi/ui/manga/MangaScreen.kt")

        manga shouldNotContainSource """isHentaiEnabled"""
        manga shouldNotContainSource """isConfigurableSource"""
        manga shouldNotContainSource """ConfigurableSource"""
        manga shouldNotContainSource """SettingsEhScreen"""
        manga shouldNotContainSource """anyIs"""
        manga shouldNotContainSource """isEhBasedSource"""
        manga shouldContainSource
            """onClickSourceSettingsClicked\s*=\s*\{\s*navigator\.push\(SourcePreferencesRoute\(successState\.source\.id\)\)\s*\}"""
    }

    @Test
    fun `sources dialog shows a source settings row outside the extension info gate`() {
        val sources = app("eu/kanade/presentation/browse/SourcesScreen.kt")

        sources shouldContainSource """onClickSourceSettings\s*:\s*\(\(\)\s*->\s*Unit\)\?\s*=\s*null"""
        sources shouldContainSource
            """if\s*\(onClickSourceSettings\s*!=\s*null\)\s*\{\s*Text\(\s*text\s*=\s*stringResource\(MR\.strings\.source_settings\),[\s\S]*?\.clickable\(onClick\s*=\s*onClickSourceSettings\)"""
        val extensionInfoBlock = blockAfter(sources, "if (onClickSettings != null &&")
        extensionInfoBlock shouldContainSource """MR\.strings\.label_extension_info"""
        extensionInfoBlock shouldNotContainSource """source_settings"""
        extensionInfoBlock shouldNotContainSource """onClickSourceSettings"""
    }

    @Test
    fun `sources tab passes a source settings action and closes the dialog`() {
        val sourcesTab = app("eu/kanade/tachiyomi/ui/browse/source/SourcesTab.kt")

        sourcesTab shouldContainSource
            """onClickSourceSettings\s*=\s*\{\s*navigator\.push\(SourcePreferencesRoute\(source\.id\)\)\s*viewModel\.closeDialog\(\)\s*\}"""
        sourcesTab shouldContainSource
            """onClickSettings\s*=\s*\{[\s\S]*?ExtensionDetailsRoute\(source\.installedExtension!!\.pkgName\)"""
    }

    private fun blockAfter(source: String, marker: String): String {
        val start = source.indexOf(marker)
        check(start >= 0) { "missing marker: $marker" }
        val open = source.indexOf('{', start)
        check(open > start) { "no block for: $marker" }
        return balanced(source, open)
    }

    private fun elseBlockAfter(source: String, marker: String): String {
        val start = source.indexOf(marker)
        check(start >= 0) { "missing marker: $marker" }
        val open = source.indexOf('{', start)
        check(open > start) { "no block for: $marker" }
        val afterBlock = open + balanced(source, open).length
        val elseStart = source.indexOf("else", afterBlock)
        check(elseStart >= 0) { "no else after: $marker" }
        val elseOpen = source.indexOf('{', elseStart)
        check(elseOpen > elseStart) { "no else block for: $marker" }
        return balanced(source, elseOpen)
    }

    private fun depthAt(source: String, index: Int): Int {
        var depth = 0
        for (i in 0 until index) {
            when (source[i]) {
                '{' -> depth++
                '}' -> depth--
            }
        }
        return depth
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
