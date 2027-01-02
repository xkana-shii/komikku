package eu.kanade.presentation.browse.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import eu.kanade.presentation.library.components.LanguageBadge
import mihon.app.di.appGraph
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.CollectionsBookmark
import tachiyomi.domain.source.model.legacyLangOf
import tachiyomi.presentation.core.components.Badge
import tachiyomi.presentation.core.util.collectAsState

@Composable
internal fun InLibraryBadge(enabled: Boolean) {
    if (enabled) {
        Badge(
            imageVector = MaterialSymbols.Rounded.CollectionsBookmark,
        )
    }
}

@Composable
internal fun OtherLanguageBadge(language: String?, expected: String?) {
    if (language == null || expected == null || language.equals(expected, ignoreCase = true)) return
    LanguageBadge(isLocal = false, language = legacyLangOf(language))
}

// KNS -->
/** The setting for screens that don't hold it themselves, such as the feeds. */
@Composable
internal fun rememberShowContentRating(): Boolean {
    val context = LocalContext.current
    val show by remember(context) { context.appGraph.sourcePreferences.showContentRating }.collectAsState()
    return show
}
// KNS <--
