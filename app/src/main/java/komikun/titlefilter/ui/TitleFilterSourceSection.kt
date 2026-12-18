package komikun.titlefilter.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.more.settings.widget.PreferenceGroupHeader
import eu.kanade.presentation.more.settings.widget.SwitchPreferenceWidget
import eu.kanade.presentation.more.settings.widget.TextPreferenceWidget
import komikun.titlefilter.TitleFilterPreferences
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun TitleFilterSourceSection(
    sourceId: Long,
    preferences: TitleFilterPreferences,
    onOpenPatterns: () -> Unit,
) {
    val enabled by remember(preferences, sourceId) {
        preferences.sourceOverrideEnabledChanges(sourceId)
    }.collectAsState(initial = preferences.isSourceOverrideEnabled(sourceId))
    val config by remember(preferences, sourceId) {
        preferences.sourceConfigChanges(sourceId)
    }.collectAsState(initial = preferences.sourceConfig(sourceId))
    val state = TitleFilterSourceSectionState(overrideEnabled = enabled, config = config)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        PreferenceGroupHeader(title = stringResource(KMR.strings.pref_title_filter_title))
        SwitchPreferenceWidget(
            title = stringResource(KMR.strings.title_filter_source_override_enabled),
            subtitle = stringResource(KMR.strings.title_filter_source_override_enabled_summary),
            checked = enabled,
            onCheckedChanged = { newValue ->
                preferences.setSourceOverrideEnabled(sourceId, newValue)
            },
        )
        if (state.showOverrideControls) {
            SwitchPreferenceWidget(
                title = stringResource(KMR.strings.pref_title_filter_strip_leading_brackets),
                subtitle = stringResource(KMR.strings.pref_title_filter_strip_leading_brackets_summary),
                checked = state.leadingBracketsChecked,
                onCheckedChanged = { newValue ->
                    preferences.setSourceConfig(
                        sourceId,
                        config.copy(stripLeadingBrackets = newValue),
                    )
                },
            )
            SwitchPreferenceWidget(
                title = stringResource(KMR.strings.pref_title_filter_strip_trailing_brackets),
                subtitle = stringResource(KMR.strings.pref_title_filter_strip_trailing_brackets_summary),
                checked = state.trailingBracketsChecked,
                onCheckedChanged = { newValue ->
                    preferences.setSourceConfig(
                        sourceId,
                        config.copy(stripTrailingBrackets = newValue),
                    )
                },
            )
            TextPreferenceWidget(
                title = stringResource(KMR.strings.title_filter_source_patterns),
                subtitle = stringResource(
                    KMR.strings.title_filter_source_patterns_summary,
                    state.patternCount,
                ),
                onPreferenceClick = onOpenPatterns,
            )
        } else {
            TextPreferenceWidget(
                title = stringResource(KMR.strings.title_filter_source_using_global),
            )
        }
    }
}
