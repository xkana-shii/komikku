package komikun.titlefilter.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.more.settings.widget.SwitchPreferenceWidget
import eu.kanade.presentation.more.settings.widget.TextPreferenceWidget
import eu.kanade.tachiyomi.source.Source
import komikun.titlefilter.TitleFilterPreferences
import mihon.app.di.appGraph
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.TitleFilterPatternsRoute
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun TitleFilterSourceOverridesScreen() {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val preferences = remember(context) { context.appGraph.titleFilterPreferences }
    val sourcesFlow = remember(context) { context.appGraph.sourceManager.sources }
    val sources by sourcesFlow.collectAsState(initial = emptyList<Source>())
    var query by remember { mutableStateOf("") }

    val filteredSources = remember(sources, query) {
        val trimmed = query.trim()
        sources
            .filter { source ->
                trimmed.isEmpty() ||
                    source.name.contains(trimmed, ignoreCase = true) ||
                    source.lang.contains(trimmed, ignoreCase = true) ||
                    source.id.toString() == trimmed
            }
            .sortedBy { it.name.lowercase() }
    }

    Scaffold(
        topBar = { scrollBehavior ->
            AppBar(
                title = stringResource(KMR.strings.title_filter_source_overrides_title),
                navigateUp = navigator::pop,
                scrollBehavior = scrollBehavior,
            )
        },
    ) { contentPadding ->
        LazyColumn(contentPadding = contentPadding) {
            item {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    label = { Text(text = stringResource(KMR.strings.title_filter_source_overrides_search)) },
                    singleLine = true,
                )
            }
            if (filteredSources.isEmpty()) {
                item {
                    Text(
                        text = stringResource(KMR.strings.title_filter_source_overrides_empty),
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            items(filteredSources, key = { it.id }) { source ->
                Column {
                    SourceOverrideItem(
                        source = source,
                        preferences = preferences,
                        onOpenPatterns = {
                            navigator.push(TitleFilterPatternsRoute(sourceId = source.id))
                        },
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun SourceOverrideItem(
    source: Source,
    preferences: TitleFilterPreferences,
    onOpenPatterns: () -> Unit,
) {
    val enabledPreference = remember(preferences, source.id) {
        preferences.sourceOverrideEnabledPreference(source.id)
    }
    var enabled by remember(source.id) { mutableStateOf(enabledPreference.get()) }
    var config by remember(source.id) { mutableStateOf(preferences.sourceConfig(source.id)) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
            Text(
                text = source.name,
                style = MaterialTheme.typography.titleMedium,
            )
            if (source.lang.isNotBlank()) {
                Text(
                    text = source.lang.uppercase(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        SwitchPreferenceWidget(
            title = stringResource(KMR.strings.title_filter_source_override_enabled),
            subtitle = stringResource(KMR.strings.title_filter_source_override_enabled_summary),
            checked = enabled,
            onCheckedChanged = { newValue ->
                enabled = newValue
                enabledPreference.set(newValue)
            },
        )
        if (enabled) {
            SwitchPreferenceWidget(
                title = stringResource(KMR.strings.pref_title_filter_strip_leading_brackets),
                subtitle = stringResource(KMR.strings.pref_title_filter_strip_leading_brackets_summary),
                checked = config.stripLeadingBrackets,
                onCheckedChanged = { newValue ->
                    val updated = config.copy(stripLeadingBrackets = newValue)
                    config = updated
                    preferences.setSourceConfig(source.id, updated)
                },
            )
            SwitchPreferenceWidget(
                title = stringResource(KMR.strings.pref_title_filter_strip_trailing_brackets),
                subtitle = stringResource(KMR.strings.pref_title_filter_strip_trailing_brackets_summary),
                checked = config.stripTrailingBrackets,
                onCheckedChanged = { newValue ->
                    val updated = config.copy(stripTrailingBrackets = newValue)
                    config = updated
                    preferences.setSourceConfig(source.id, updated)
                },
            )
            TextPreferenceWidget(
                title = stringResource(KMR.strings.title_filter_source_patterns),
                subtitle = stringResource(KMR.strings.title_filter_source_patterns_summary, config.patterns.size),
                onPreferenceClick = onOpenPatterns,
            )
        } else {
            TextPreferenceWidget(
                title = stringResource(KMR.strings.title_filter_source_using_global),
            )
        }
    }
}
