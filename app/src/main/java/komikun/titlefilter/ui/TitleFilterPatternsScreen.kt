package komikun.titlefilter.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.AppBar
import komikun.titlefilter.TitleFilterEngine
import komikun.titlefilter.TitleFilterPattern
import komikun.titlefilter.TitleFilterPatternType
import mihon.app.di.appGraph
import mihon.core.navigation.LocalNavigator
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun TitleFilterPatternsScreen(sourceId: Long? = null) {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val preferences = remember(context) { context.appGraph.titleFilterPreferences }
    var patterns by remember(sourceId) {
        mutableStateOf(
            if (sourceId == null) {
                preferences.globalConfig().patterns
            } else {
                preferences.sourceConfig(sourceId).patterns
            },
        )
    }

    fun updatePatterns(newPatterns: List<TitleFilterPattern>) {
        patterns = newPatterns
        if (sourceId == null) {
            preferences.setGlobalConfig(preferences.globalConfig().copy(patterns = newPatterns))
        } else {
            preferences.setSourceConfig(sourceId, preferences.sourceConfig(sourceId).copy(patterns = newPatterns))
        }
    }

    Scaffold(
        topBar = { scrollBehavior ->
            AppBar(
                title = stringResource(KMR.strings.title_filter_patterns_title),
                navigateUp = navigator::pop,
                scrollBehavior = scrollBehavior,
            )
        },
    ) { contentPadding ->
        LazyColumn(contentPadding = contentPadding) {
            if (patterns.isEmpty()) {
                item {
                    Text(
                        text = stringResource(KMR.strings.title_filter_patterns_empty),
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            itemsIndexed(patterns) { index, pattern ->
                PatternRow(
                    pattern = pattern,
                    canMoveUp = index > 0,
                    canMoveDown = index < patterns.lastIndex,
                    onPatternChange = { changed ->
                        updatePatterns(patterns.toMutableList().also { it[index] = changed })
                    },
                    onMoveUp = {
                        if (index > 0) {
                            updatePatterns(
                                patterns.toMutableList().also {
                                    val moved = it.removeAt(index)
                                    it.add(index - 1, moved)
                                },
                            )
                        }
                    },
                    onMoveDown = {
                        if (index < patterns.lastIndex) {
                            updatePatterns(
                                patterns.toMutableList().also {
                                    val moved = it.removeAt(index)
                                    it.add(index + 1, moved)
                                },
                            )
                        }
                    },
                    onRemove = {
                        updatePatterns(patterns.toMutableList().also { it.removeAt(index) })
                    },
                )
            }
            item {
                TextButton(
                    onClick = {
                        updatePatterns(patterns + TitleFilterPattern(TitleFilterPatternType.PREFIX, ""))
                    },
                    modifier = Modifier.padding(horizontal = 8.dp),
                ) {
                    Text(text = stringResource(KMR.strings.title_filter_pattern_add))
                }
            }
        }
    }
}

@Composable
private fun PatternRow(
    pattern: TitleFilterPattern,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onPatternChange: (TitleFilterPattern) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRemove: () -> Unit,
) {
    val invalidRegex = pattern.type == TitleFilterPatternType.REGEX &&
        pattern.pattern.isNotEmpty() &&
        !TitleFilterEngine.isValidPattern(pattern)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TitleFilterPatternType.entries.forEach { type ->
                FilterChip(
                    selected = pattern.type == type,
                    onClick = { onPatternChange(pattern.copy(type = type)) },
                    label = { Text(text = patternTypeLabel(type)) },
                )
            }
        }
        OutlinedTextField(
            value = pattern.pattern,
            onValueChange = { onPatternChange(pattern.copy(pattern = it)) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(text = stringResource(KMR.strings.title_filter_pattern_text)) },
            placeholder = if (pattern.type == TitleFilterPatternType.REGEX) {
                { Text(text = stringResource(KMR.strings.title_filter_pattern_regex_hint)) }
            } else {
                null
            },
            isError = invalidRegex,
            supportingText = if (invalidRegex) {
                { Text(text = stringResource(KMR.strings.title_filter_pattern_invalid_regex)) }
            } else {
                null
            },
            singleLine = true,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = onMoveUp, enabled = canMoveUp) {
                Text(text = stringResource(KMR.strings.title_filter_pattern_move_up))
            }
            TextButton(onClick = onMoveDown, enabled = canMoveDown) {
                Text(text = stringResource(KMR.strings.title_filter_pattern_move_down))
            }
            TextButton(onClick = onRemove) {
                Text(text = stringResource(KMR.strings.title_filter_pattern_remove))
            }
        }
    }
}

@Composable
private fun patternTypeLabel(type: TitleFilterPatternType): String = when (type) {
    TitleFilterPatternType.PREFIX -> stringResource(KMR.strings.title_filter_pattern_prefix)
    TitleFilterPatternType.SUFFIX -> stringResource(KMR.strings.title_filter_pattern_suffix)
    TitleFilterPatternType.REGEX -> stringResource(KMR.strings.title_filter_pattern_regex)
}
