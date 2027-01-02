package eu.kanade.presentation.manga.components

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tachiyomi.domain.chapter.service.MissingCounts
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.SECONDARY_ALPHA
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun ChapterHeader(
    enabled: Boolean,
    chapterCount: Int?,
    missingCounts: MissingCounts,
    onClick: () -> Unit,
    // KNS -->
    /** Long press resets the chapter filters, sort and display to their defaults (TachiyomiSY-with-discord-RPC). */
    onLongClick: () -> Unit,
    // KNS <--
    modifier: Modifier = Modifier,
) {
    // KNS -->
    val haptic = LocalHapticFeedback.current
    // KNS <--
    Row(
        // KMK <--
        modifier = modifier
            .fillMaxWidth()
            // KNS -->
            .combinedClickable(
                enabled = enabled,
                onClick = onClick,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick()
                },
            )
            // KNS <--
            .padding(horizontal = 16.dp, vertical = 4.dp),
        // KMK -->
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // KMK <--
        Column(
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
        ) {
            Text(
                text = if (chapterCount == null) {
                    stringResource(MR.strings.chapters)
                } else {
                    pluralStringResource(MR.plurals.manga_num_chapters, count = chapterCount, chapterCount)
                },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )

            MissingChaptersWarning(missingCounts)
        }
    }
}

@Composable
private fun MissingChaptersWarning(missingCounts: MissingCounts) {
    if (missingCounts.volumes == 0 && missingCounts.chapters == 0) {
        return
    }

    val text = listOfNotNull(
        missingCounts.volumes.takeIf { it > 0 }?.let {
            pluralStringResource(MR.plurals.missing_volumes, count = it, it)
        },
        missingCounts.chapters.takeIf { it > 0 }?.let {
            pluralStringResource(MR.plurals.missing_chapters, count = it, it)
        },
    ).joinToString(" · ")
    Text(
        text = text,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error.copy(alpha = SECONDARY_ALPHA),
    )
}
