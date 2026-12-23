package eu.kanade.presentation.browse.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import mihon.app.di.appGraph
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.CollectionsBookmark
import tachiyomi.domain.manga.model.ContentRating
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.Badge
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState

@Composable
internal fun InLibraryBadge(enabled: Boolean) {
    if (enabled) {
        Badge(
            imageVector = MaterialSymbols.Rounded.CollectionsBookmark,
        )
    }
}

/** Shows the entry's language when it differs from its source's. */
@Composable
internal fun LanguageBadge(language: String?, sourceLanguage: String?) {
    // KNS --> related entries and recommendations don't say which source's language to compare with
    if (sourceLanguage == null) return
    // KNS <--
    if (language == null || language.equals(sourceLanguage, ignoreCase = true)) return
    Badge(
        text = language.uppercase(),
        color = MaterialTheme.colorScheme.tertiary,
        textColor = MaterialTheme.colorScheme.onTertiary,
    )
}

@Composable
internal fun ContentRatingBadge(contentRating: ContentRating?) {
    val label = when (contentRating) {
        ContentRating.Everyone -> MR.strings.content_rating_everyone_short
        ContentRating.Teen -> MR.strings.content_rating_teen_short
        ContentRating.Mature -> MR.strings.content_rating_mature_short
        ContentRating.Adults -> MR.strings.content_rating_adults_short
        null -> return
    }
    Badge(
        text = stringResource(label),
        color = MaterialTheme.colorScheme.tertiary,
        textColor = MaterialTheme.colorScheme.onTertiary,
    )
}

// KNS -->
/** The setting for screens that don't hold it themselves, such as the feeds. */
@Composable
internal fun rememberShowContentRatingBadge(): Boolean {
    val context = LocalContext.current
    val show by remember(context) { context.appGraph.sourcePreferences.showContentRatingBadge }.collectAsState()
    return show
}
// KNS <--
