package eu.kanade.presentation.manga

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowColumn
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Typography
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastMaxOfOrNull
import eu.kanade.domain.manga.interactor.DuplicateCheck
import eu.kanade.presentation.components.AdaptiveSheet
import eu.kanade.presentation.components.TabbedDialogPaddings
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.presentation.manga.components.RatioSwitchToPanorama
import eu.kanade.presentation.more.settings.LocalPreferenceMinHeight
import eu.kanade.presentation.more.settings.widget.TextPreferenceWidget
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SManga
import mihon.app.di.appGraph
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Add
import mihon.icons.materialsymbols.rounded.AttachMoney
import mihon.icons.materialsymbols.rounded.Block
import mihon.icons.materialsymbols.rounded.Check
import mihon.icons.materialsymbols.rounded.Close
import mihon.icons.materialsymbols.rounded.DoneAll
import mihon.icons.materialsymbols.rounded.Person
import mihon.icons.materialsymbols.rounded.Schedule
import mihon.icons.materialsymbols.roundedfilled.Brush
import mihon.icons.materialsymbols.roundedfilled.Pause
import mihon.icons.materialsymbols.roundedfilled.Warning
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaStatus
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.source.model.StubSource
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.Badge
import tachiyomi.presentation.core.components.BadgeGroup
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import tachiyomi.presentation.core.util.secondaryItemAlpha

@Composable
fun DuplicateMangaDialog(
    duplicates: List<MangaWithChapterCount>,
    onDismissRequest: () -> Unit,
    onConfirm: () -> Unit,
    onOpenManga: (manga: Manga) -> Unit,
    onMigrate: (manga: Manga) -> Unit,
    modifier: Modifier = Modifier,
    // KMK -->
    targetManga: Manga,
    bulkFavoriteManga: Manga? = null,
    // KNS -->
    incomingChapterCount: Long? = null,
    // KNS <--
    onAllowAllDuplicate: () -> Unit = {},
    onSkipAllDuplicate: () -> Unit = {},
    onSkipDuplicate: () -> Unit = {},
    stopRunning: () -> Unit = {},
    // KMK <--
) {
    val context = LocalContext.current
    val sourceManager = remember { context.appGraph.sourceManager }
    val minHeight = LocalPreferenceMinHeight.current
    val horizontalPadding = PaddingValues(horizontal = TabbedDialogPaddings.Horizontal)
    val horizontalPaddingModifier = Modifier.padding(horizontalPadding)
    // KNS -->
    // The dialog opens from a local check; the incoming entry's details and chapters load from its source here,
    // in the background, and its card updates in place
    val checker = remember { context.appGraph.checkDuplicateLibraryManga }
    val incoming by produceState(
        initialValue = DuplicateCheck(targetManga, incomingChapterCount, duplicates),
        targetManga.id,
    ) {
        value = DuplicateCheck(targetManga, incomingChapterCount, duplicates)
        if (checker.canEnrich(targetManga, incomingChapterCount)) {
            value = runCatching { checker.enrich(value) }.getOrDefault(value)
        }
    }
    // KNS <--

    AdaptiveSheet(
        modifier = modifier,
        onDismissRequest = {
            // KMK -->
            stopRunning()
            // KMK <--
            onDismissRequest()
        },
    ) {
        Column(
            modifier = Modifier
                .padding(vertical = TabbedDialogPaddings.Vertical)
                .verticalScroll(rememberScrollState())
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
        ) {
            Text(
                text = stringResource(MR.strings.possible_duplicates_title),
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier
                    .then(horizontalPaddingModifier)
                    .padding(top = MaterialTheme.padding.small),
            )

            // KMK -->
            Text(
                text = targetManga.title,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.then(horizontalPaddingModifier),
            )
            // KMK <--

            Text(
                // KNS -->
                text = stringResource(KMR.strings.duplicate_summary_compare),
                // KNS <--
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.then(horizontalPaddingModifier),
            )

            // KNS -->
            val cardHeight = getMaximumMangaCardHeight(duplicates.map { it.manga } + incoming.manga)
            // No outer horizontal padding: the library carousel scrolls to the sheet's edge like the Feed rows,
            // its first card starting at the dialog's text inset; the incoming side keeps its own end inset
            Row(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Box(modifier = Modifier.padding(start = TabbedDialogPaddings.Horizontal)) {
                        ColumnLabel(stringResource(KMR.strings.duplicate_in_library))
                    }
                    // Same configuration as the Feed rows; the state keeps the position across recompositions
                    LazyRow(
                        state = rememberLazyListState(),
                        contentPadding = PaddingValues(
                            start = TabbedDialogPaddings.Horizontal,
                            end = MaterialTheme.padding.small,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
                        modifier = Modifier
                            .height(cardHeight)
                            .fillMaxWidth(),
                    ) {
                        items(
                            items = duplicates,
                            key = { it.manga.id },
                        ) {
                            DuplicateMangaListItem(
                                manga = it.manga,
                                chapterCount = it.chapterCount,
                                getSource = { sourceManager.getOrStub(it.manga.source) },
                                onMigrate = { onMigrate(it.manga) },
                                onOpenManga = { onOpenManga(it.manga) },
                            )
                        }
                    }
                }

                VerticalDivider(
                    modifier = Modifier
                        .padding(horizontal = MaterialTheme.padding.small)
                        .height(cardHeight + 24.dp),
                )

                // Fixed width so the incoming card never moves or gets squeezed while the left side scrolls
                Column(
                    modifier = Modifier
                        .padding(end = TabbedDialogPaddings.Horizontal)
                        .width(MangaCardWidth),
                ) {
                    ColumnLabel(stringResource(KMR.strings.duplicate_adding))
                    Box(modifier = Modifier.height(cardHeight)) {
                        DuplicateMangaListItem(
                            manga = incoming.manga,
                            chapterCount = incoming.chapterCount,
                            getSource = { sourceManager.getOrStub(targetManga.source) },
                            // The incoming entry never migrates; tapping or long pressing it only opens it
                            onMigrate = null,
                            onOpenManga = { onOpenManga(targetManga) },
                            allowPanorama = false,
                        )
                    }
                }
            }
            // KNS <--

            // KMK -->
            if (bulkFavoriteManga != null) {
                Column(
                    modifier = horizontalPaddingModifier
                        .padding(bottom = MaterialTheme.padding.medium),
                ) {
                    HorizontalDivider()

                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceAround,
                    ) {
                        FlowColumn {
                            TextButton(
                                onClick = {
                                    onDismissRequest()
                                    onConfirm()
                                },
                                Modifier.align(Alignment.CenterHorizontally),
                            ) {
                                Text(text = stringResource(MR.strings.action_add_anyway))
                            }

                            TextButton(
                                onClick = {
                                    onDismissRequest()
                                    onAllowAllDuplicate()
                                },
                                Modifier.align(Alignment.CenterHorizontally),
                            ) {
                                Text(text = stringResource(KMR.strings.action_allow_all_duplicate_manga))
                            }
                        }

                        FlowColumn {
                            TextButton(
                                onClick = {
                                    onDismissRequest()
                                    onSkipDuplicate()
                                },
                                Modifier.align(Alignment.CenterHorizontally),
                            ) {
                                Text(text = stringResource(KMR.strings.action_skip_duplicate_manga))
                            }

                            TextButton(
                                onClick = {
                                    onDismissRequest()
                                    onSkipAllDuplicate()
                                },
                                Modifier.align(Alignment.CenterHorizontally),
                            ) {
                                Text(text = stringResource(KMR.strings.action_skip_all_duplicate_manga))
                            }
                        }

                        FlowColumn {
                            TextButton(
                                onClick = {
                                    onOpenManga(bulkFavoriteManga)
                                },
                                Modifier.align(Alignment.CenterHorizontally),
                            ) {
                                Text(text = stringResource(MR.strings.action_show_manga))
                            }

                            TextButton(
                                onClick = {
                                    stopRunning()
                                    onDismissRequest()
                                },
                                Modifier.align(Alignment.CenterHorizontally),
                            ) {
                                Text(text = stringResource(MR.strings.action_cancel))
                            }
                        }
                    }
                }
            } else {
                // KMK <--
                Column(modifier = horizontalPaddingModifier) {
                    HorizontalDivider()

                    TextPreferenceWidget(
                        title = stringResource(MR.strings.action_add_anyway),
                        icon = MaterialSymbols.Rounded.Add,
                        onPreferenceClick = {
                            onDismissRequest()
                            onConfirm()
                        },
                        modifier = Modifier.clip(CircleShape),
                    )
                }

                OutlinedButton(
                    onClick = onDismissRequest,
                    modifier = Modifier
                        .then(horizontalPaddingModifier)
                        .padding(bottom = MaterialTheme.padding.medium)
                        .heightIn(min = minHeight)
                        .fillMaxWidth(),
                ) {
                    Text(
                        modifier = Modifier.padding(vertical = MaterialTheme.padding.extraSmall),
                        text = stringResource(MR.strings.action_cancel),
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
        }
    }
}

@Composable
private fun DuplicateMangaListItem(
    manga: Manga,
    // KNS -->
    chapterCount: Long?,
    getSource: suspend () -> Source,
    onOpenManga: (() -> Unit)?,
    onMigrate: (() -> Unit)?,
    allowPanorama: Boolean = true,
    // KNS <--
) {
    // KMK -->
    val usePanoramaPreference by LocalContext.current.appGraph.uiPreferences.usePanoramaCoverAlways.collectAsState()
    // KNS -->
    val usePanoramaCover = usePanoramaPreference && allowPanorama
    // KNS <--
    val coverRatio = remember { mutableFloatStateOf(1f) }
    val coverIsWide = coverRatio.floatValue <= RatioSwitchToPanorama
    // KMK <--

    val source by produceState<Source?>(initialValue = null) { value = getSource() }
    Column(
        modifier = Modifier
            // KNS -->
            .fillMaxHeight()
            // KNS <--
            // KMK -->
            .then(
                if (usePanoramaCover && coverIsWide) {
                    Modifier.width(MangaCardPanoramaWidth)
                } else {
                    Modifier.width(MangaCardWidth)
                },
            )
            // KMK <--
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surface)
            // KNS -->
            .then(
                if (onMigrate != null) {
                    Modifier.combinedClickable(
                        onLongClick = onOpenManga,
                        onClick = onMigrate,
                    )
                } else if (onOpenManga != null) {
                    Modifier.combinedClickable(
                        onLongClick = onOpenManga,
                        onClick = onOpenManga,
                    )
                } else {
                    Modifier
                },
            )
            // KNS <--
            .padding(MaterialTheme.padding.small),
    ) {
        // KMK -->
        Box(
            modifier = Modifier
                .fillMaxWidth(),
        ) {
            if (usePanoramaCover && coverIsWide) {
                MangaCover.Panorama(
                    modifier = Modifier
                        .align(Alignment.Center),
                    data = manga,
                    onCoverLoaded = { _, result ->
                        val image = result.result.image
                        coverRatio.floatValue = image.height.toFloat() / image.width
                    },
                )
            } else {
                MangaCover.Book(
                    modifier = Modifier
                        .align(Alignment.Center),
                    data = manga,
                    onCoverLoaded = { _, result ->
                        val image = result.result.image
                        coverRatio.floatValue = image.height.toFloat() / image.width
                    },
                )
            }
            // KNS -->
            if (chapterCount != null && chapterCount > 0) {
                BadgeGroup(
                    modifier = Modifier
                        .padding(4.dp)
                        .align(Alignment.TopStart),
                ) {
                    Badge(
                        color = MaterialTheme.colorScheme.secondary,
                        textColor = MaterialTheme.colorScheme.onSecondary,
                        text = pluralStringResource(
                            MR.plurals.manga_num_chapters,
                            chapterCount.toInt(),
                            chapterCount,
                        ),
                    )
                }
            }
            // KNS <--
        }
        // KMK <--

        Spacer(modifier = Modifier.height(MaterialTheme.padding.extraSmall))

        Text(
            text = manga.title,
            style = MaterialTheme.typography.titleSmall,
            overflow = TextOverflow.Ellipsis,
            maxLines = 2,
        )

        if (!manga.author.isNullOrBlank()) {
            MangaDetailRow(
                text = manga.author!!,
                iconImageVector = MaterialSymbols.Rounded.Person,
                maxLines = 2,
            )
        }

        if (!manga.artist.isNullOrBlank() && manga.author != manga.artist) {
            MangaDetailRow(
                text = manga.artist!!,
                iconImageVector = MaterialSymbols.RoundedFilled.Brush,
                maxLines = 2,
            )
        }

        // KNS -->
        if (manga.status != MangaStatus.Unknown) {
            // KNS <--
            MangaDetailRow(
                text = when (manga.status) {
                    MangaStatus.Ongoing -> stringResource(MR.strings.ongoing)
                    MangaStatus.Completed -> stringResource(MR.strings.completed)
                    MangaStatus.Licensed -> stringResource(MR.strings.licensed)
                    MangaStatus.PublishingFinished -> stringResource(MR.strings.publishing_finished)
                    MangaStatus.Cancelled -> stringResource(MR.strings.cancelled)
                    MangaStatus.OnHiatus -> stringResource(MR.strings.on_hiatus)
                    else -> stringResource(MR.strings.unknown)
                },
                iconImageVector = when (manga.status) {
                    MangaStatus.Ongoing -> MaterialSymbols.Rounded.Schedule
                    MangaStatus.Completed -> MaterialSymbols.Rounded.DoneAll
                    MangaStatus.Licensed -> MaterialSymbols.Rounded.AttachMoney
                    MangaStatus.PublishingFinished -> MaterialSymbols.Rounded.Check
                    MangaStatus.Cancelled -> MaterialSymbols.Rounded.Close
                    MangaStatus.OnHiatus -> MaterialSymbols.RoundedFilled.Pause
                    else -> MaterialSymbols.Rounded.Block
                },
            )
            // KNS -->
        }
        // KNS <--

        Spacer(modifier = Modifier.weight(1f))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
        ) {
            if (source is StubSource) {
                Icon(
                    imageVector = MaterialSymbols.RoundedFilled.Warning,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.error,
                )
            }
            Text(
                text = source?.name.orEmpty(),
                style = MaterialTheme.typography.labelSmall,
                overflow = TextOverflow.Ellipsis,
                maxLines = 1,
            )
        }
    }
}

// KNS -->
@Composable
private fun ColumnLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(bottom = MaterialTheme.padding.extraSmall),
    )
}

/** Shown while the details of the manga being added are loaded to look for duplicates. */
@Composable
fun CheckingDuplicatesDialog(onDismissRequest: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
        text = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(modifier = Modifier.size(28.dp))
                Text(text = stringResource(KMR.strings.duplicate_checking))
            }
        },
    )
}

/** An inconclusive local check must never silently add a possibly duplicated title. */
@Composable
fun DuplicateCheckFailedDialog(onDismissRequest: () -> Unit, onRetry: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = {
            TextButton(onClick = onRetry) { Text(text = stringResource(MR.strings.action_retry)) }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) { Text(text = stringResource(MR.strings.action_cancel)) }
        },
        text = { Text(text = stringResource(KMR.strings.duplicate_check_failed)) },
    )
}
// KNS <--

@Composable
private fun MangaDetailRow(
    text: String,
    iconImageVector: ImageVector,
    maxLines: Int = 1,
) {
    Row(
        modifier = Modifier
            .secondaryItemAlpha()
            .padding(top = MaterialTheme.padding.extraSmall),
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = iconImageVector,
            contentDescription = null,
            modifier = Modifier.size(MangaDetailsIconWidth),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            overflow = TextOverflow.Ellipsis,
            maxLines = maxLines,
        )
    }
}

@Composable
private fun getMaximumMangaCardHeight(duplicates: List<Manga>): Dp {
    val density = LocalDensity.current
    val typography = MaterialTheme.typography
    val textMeasurer = rememberTextMeasurer()

    val smallPadding = with(density) { MaterialTheme.padding.small.roundToPx() }
    val extraSmallPadding = with(density) { MaterialTheme.padding.extraSmall.roundToPx() }

    val width = with(density) { MangaCardWidth.roundToPx() - (2 * smallPadding) }
    val iconWidth = with(density) { MangaDetailsIconWidth.roundToPx() }

    val coverHeight = width / MangaCover.Book.ratio
    val constraints = Constraints(maxWidth = width)
    val detailsConstraints = Constraints(maxWidth = width - iconWidth - extraSmallPadding)

    return remember(
        duplicates,
        density,
        typography,
        textMeasurer,
        smallPadding,
        extraSmallPadding,
        coverHeight,
        constraints,
        detailsConstraints,
    ) {
        duplicates.fastMaxOfOrNull {
            calculateMangaCardHeight(
                manga = it,
                density = density,
                typography = typography,
                textMeasurer = textMeasurer,
                smallPadding = smallPadding,
                extraSmallPadding = extraSmallPadding,
                coverHeight = coverHeight,
                constraints = constraints,
                detailsConstraints = detailsConstraints,
            )
        }
            ?: 0.dp
    }
}

private fun calculateMangaCardHeight(
    manga: Manga,
    density: Density,
    typography: Typography,
    textMeasurer: TextMeasurer,
    smallPadding: Int,
    extraSmallPadding: Int,
    coverHeight: Float,
    constraints: Constraints,
    detailsConstraints: Constraints,
): Dp {
    val titleHeight = textMeasurer.measureHeight(manga.title, typography.titleSmall, 2, constraints)
    val authorHeight = if (!manga.author.isNullOrBlank()) {
        textMeasurer.measureHeight(manga.author!!, typography.bodySmall, 2, detailsConstraints)
    } else {
        0
    }
    val artistHeight = if (!manga.artist.isNullOrBlank() && manga.author != manga.artist) {
        textMeasurer.measureHeight(manga.artist!!, typography.bodySmall, 2, detailsConstraints)
    } else {
        0
    }
    val statusHeight = textMeasurer.measureHeight("", typography.bodySmall, 2, detailsConstraints)
    val sourceHeight = textMeasurer.measureHeight("", typography.labelSmall, 1, constraints)

    val totalHeight = coverHeight + titleHeight + authorHeight + artistHeight + statusHeight + sourceHeight
    return with(density) { ((2 * smallPadding) + totalHeight + (5 * extraSmallPadding)).toDp() }
}

private fun TextMeasurer.measureHeight(
    text: String,
    style: TextStyle,
    maxLines: Int,
    constraints: Constraints,
): Int = measure(
    text = text,
    style = style,
    overflow = TextOverflow.Ellipsis,
    maxLines = maxLines,
    constraints = constraints,
)
    .size
    .height

private val MangaCardWidth = 152.dp
private val MangaDetailsIconWidth = 16.dp

// KMK -->
private val MangaCardPanoramaWidth = 322.dp
// KMK <--
