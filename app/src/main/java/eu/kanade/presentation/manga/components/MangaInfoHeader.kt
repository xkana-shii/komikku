package eu.kanade.presentation.manga.components

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.graphics.res.animatedVectorResource
import androidx.compose.animation.graphics.res.rememberAnimatedVectorPainter
import androidx.compose.animation.graphics.vector.AnimatedImageVector
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.mikepenz.markdown.model.markdownAnnotator
import com.mikepenz.markdown.model.markdownAnnotatorConfig
import com.mikepenz.markdown.utils.getUnescapedTextInNode
import eu.kanade.presentation.components.DropdownMenu
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.coil.SourceImage
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.util.system.copyToClipboard
import komikun.titlefilter.TitleFilterUi
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import mihon.app.di.appGraph
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.CallMerge
import mihon.icons.materialsymbols.rounded.AttachMoney
import mihon.icons.materialsymbols.rounded.Block
import mihon.icons.materialsymbols.rounded.Check
import mihon.icons.materialsymbols.rounded.Close
import mihon.icons.materialsymbols.rounded.DoneAll
import mihon.icons.materialsymbols.rounded.Favorite
import mihon.icons.materialsymbols.rounded.HourglassDisabled
import mihon.icons.materialsymbols.rounded.HourglassEmpty
import mihon.icons.materialsymbols.rounded.KeyboardArrowRight
import mihon.icons.materialsymbols.rounded.Person
import mihon.icons.materialsymbols.rounded.Public
import mihon.icons.materialsymbols.rounded.Schedule
import mihon.icons.materialsymbols.rounded.Sync
import mihon.icons.materialsymbols.rounded.Translate
import mihon.icons.materialsymbols.rounded.UpdateDisabled
import mihon.icons.materialsymbols.roundedfilled.Brush
import mihon.icons.materialsymbols.roundedfilled.Favorite
import mihon.icons.materialsymbols.roundedfilled.Pause
import mihon.icons.materialsymbols.roundedfilled.Star
import mihon.icons.materialsymbols.roundedfilled.Warning
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.findChildOfType
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_NON_COMPLETED
import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaStatus
import tachiyomi.domain.source.model.legacyLang
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.material.DISABLED_ALPHA
import tachiyomi.presentation.core.components.material.TextButton
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.clickableNoIndication
import tachiyomi.presentation.core.util.collectAsState
import tachiyomi.presentation.core.util.secondaryItemAlpha
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Instant
import tachiyomi.domain.manga.model.MangaCover as DomainMangaCover

@Composable
fun MangaInfoBox(
    isTabletUi: Boolean,
    appBarPadding: Dp,
    manga: Manga,
    source: Source,
    // KMK -->
    sourceName: String,
    // KMK <--
    isStubSource: Boolean,
    // KMK -->
    isSourceIncognito: Boolean,
    // KMK <--
    onCoverClick: () -> Unit,
    // KUN -->
    doSearch: (query: String, global: Boolean, titleDerived: Boolean) -> Unit,
    // KUN <--
    onAboutClicked: (() -> Unit)?,
    modifier: Modifier = Modifier,
    // KMK -->
    librarySearch: (query: String) -> Unit,
    onSourceClick: () -> Unit,
    onCoverLoaded: (DomainMangaCover) -> Unit,
    coverRatio: MutableFloatState,
    // KMK <--
) {
    // KMK -->
    val usePanoramaCover by LocalContext.current.appGraph.uiPreferences.usePanoramaCoverMangaInfo.collectAsState()
    val topAlignCover by LocalContext.current.appGraph.uiPreferences.topAlignCover.collectAsState()
    // KMK <--
    Box(modifier = modifier) {
        // Backdrop
        val backdropGradientColors = listOf(
            Color.Transparent,
            MaterialTheme.colorScheme.background,
        )
        val banner = manga.banner
        AsyncImage(
            model = ImageRequest.Builder(LocalContext.current)
                .data(
                    if (banner != null) {
                        SourceImage(manga.source, banner)
                    } else {
                        manga
                    },
                )
                .crossfade(true)
                .build(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            // KMK -->
            onSuccess = { result ->
                val image = result.result.image
                coverRatio.floatValue = image.height.toFloat() / image.width
            },
            // KMK <--
            alignment = Alignment.TopCenter,
            modifier = Modifier
                .then(
                    if (banner != null) {
                        Modifier
                            .fillMaxWidth()
                            .height(appBarPadding + BannerHeight)
                    } else {
                        Modifier.matchParentSize()
                    },
                )
                .drawWithContent {
                    drawContent()
                    drawRect(
                        brush = Brush.verticalGradient(
                            colors = backdropGradientColors,
                            // KMK -->
                            startY = size.height / 2,
                            // KMK <--
                        ),
                    )
                }
                .then(
                    if (banner != null) {
                        Modifier.alpha(0.35f)
                    } else {
                        Modifier
                            // KMK -->
                            .background(MaterialTheme.colorScheme.surfaceTint.copy(alpha = 0.4f))
                            .blur(7.dp)
                            .alpha(0.2f)
                        // KMK <--
                    },
                ),
        )

        // Manga & source info
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
            if (!isTabletUi) {
                MangaAndSourceTitlesSmall(
                    appBarPadding = appBarPadding,
                    manga = manga,
                    source = source,
                    // KMK -->
                    sourceName = sourceName,
                    // KMK <--
                    isStubSource = isStubSource,
                    // KMK -->
                    isSourceIncognito = isSourceIncognito,
                    // KMK <--
                    onCoverClick = onCoverClick,
                    doSearch = doSearch,
                    // KMK -->
                    librarySearch = librarySearch,
                    onSourceClick = onSourceClick,
                    onCoverLoaded = onCoverLoaded,
                    coverRatio = coverRatio,
                    usePanoramaCover = usePanoramaCover,
                    topAlignCover = topAlignCover,
                    // KMK <--
                    onAboutClicked = onAboutClicked,
                )
            } else {
                MangaAndSourceTitlesLarge(
                    appBarPadding = appBarPadding,
                    manga = manga,
                    source = source,
                    // KMK -->
                    sourceName = sourceName,
                    // KMK <--
                    isStubSource = isStubSource,
                    // KMK -->
                    isSourceIncognito = isSourceIncognito,
                    // KMK <--
                    onCoverClick = onCoverClick,
                    doSearch = doSearch,
                    // KMK -->
                    librarySearch = librarySearch,
                    onSourceClick = onSourceClick,
                    onCoverLoaded = onCoverLoaded,
                    coverRatio = coverRatio,
                    usePanoramaCover = usePanoramaCover,
                    // KMK <--
                    onAboutClicked = onAboutClicked,
                )
            }
        }
    }
}

@Composable
fun MangaActionRow(
    favorite: Boolean,
    trackingCount: Int,
    nextUpdate: Instant?,
    isUserIntervalMode: Boolean,
    onAddToLibraryClicked: () -> Unit,
    onWebViewClicked: (() -> Unit)?,
    onWebViewLongClicked: (() -> Unit)?,
    onTrackingClicked: () -> Unit,
    onEditIntervalClicked: (() -> Unit)?,
    onEditCategory: (() -> Unit)?,
    // SY -->
    onMergeClicked: (() -> Unit)?,
    // SY <--
    // KMK -->
    status: MangaStatus,
    interval: Int,
    // KMK <--
    modifier: Modifier = Modifier,
) {
    // KMK -->
    val libraryPreferences: LibraryPreferences = LocalContext.current.appGraph.libraryPreferences
    val restrictions = libraryPreferences.autoUpdateMangaRestrictions.get()
    val notSkipCompleted = MANGA_NON_COMPLETED !in restrictions || status != MangaStatus.Completed
    val selectedInterval by remember(interval) { mutableIntStateOf(if (interval < 0) -interval else 0) }
    // KMK <--
    val defaultActionButtonColor = MaterialTheme.colorScheme.onSurface.copy(alpha = DISABLED_ALPHA)

    // TODO: show something better when using custom interval
    val nextUpdateDays = remember(nextUpdate, selectedInterval, notSkipCompleted) {
        return@remember if (nextUpdate != null &&
            // KMK -->
            notSkipCompleted
            // KMK <--
        ) {
            val now = Clock.System.now()
            now.daysUntil(nextUpdate, TimeZone.currentSystemDefault()).coerceAtLeast(0)
                // KMK -->
                .takeIf { selectedInterval != FetchInterval.MANUAL_DISABLE }
                ?: FetchInterval.MANUAL_DISABLE
            // KMK <--
        } else {
            null
        }
    }

    Row(modifier = modifier.padding(start = 16.dp, top = 8.dp, end = 16.dp)) {
        MangaActionButton(
            title = if (favorite) {
                stringResource(MR.strings.in_library)
            } else {
                stringResource(MR.strings.add_to_library)
            },
            icon = if (favorite) MaterialSymbols.RoundedFilled.Favorite else MaterialSymbols.Rounded.Favorite,
            color = if (favorite) MaterialTheme.colorScheme.primary else defaultActionButtonColor,
            onClick = onAddToLibraryClicked,
            onLongClick = onEditCategory,
        )
        MangaActionButton(
            title = when (nextUpdateDays) {
                null -> stringResource(MR.strings.not_applicable)
                0 -> stringResource(MR.strings.manga_interval_expected_update_soon)
                // KMK -->
                FetchInterval.MANUAL_DISABLE -> stringResource(MR.strings.disabled)
                // KMK <--
                else -> pluralStringResource(
                    MR.plurals.day,
                    count = nextUpdateDays,
                    nextUpdateDays,
                )
            },
            icon = MaterialSymbols.Rounded.HourglassEmpty
                // KMK -->
                .takeIf { nextUpdateDays != FetchInterval.MANUAL_DISABLE }
                ?: MaterialSymbols.Rounded.HourglassDisabled,
            // KMK <--
            color = if (isUserIntervalMode ||
                // KMK -->
                nextUpdateDays?.let { it <= 1 } == true
                // KMK <--
            ) {
                MaterialTheme.colorScheme.primary
            } else {
                defaultActionButtonColor
            },
            onClick = { onEditIntervalClicked?.invoke() },
        )
        MangaActionButton(
            title = if (trackingCount == 0) {
                stringResource(MR.strings.manga_tracking_tab)
            } else {
                pluralStringResource(MR.plurals.num_trackers, count = trackingCount, trackingCount)
            },
            icon = if (trackingCount == 0) MaterialSymbols.Rounded.Sync else MaterialSymbols.Rounded.Check,
            color = if (trackingCount == 0) defaultActionButtonColor else MaterialTheme.colorScheme.primary,
            onClick = onTrackingClicked,
        )
        if (onWebViewClicked != null) {
            MangaActionButton(
                title = stringResource(MR.strings.action_web_view),
                icon = MaterialSymbols.Rounded.Public,
                color = MaterialTheme.colorScheme.primary, // KMK: defaultActionButtonColor
                onClick = onWebViewClicked,
                onLongClick = onWebViewLongClicked,
            )
        }
        // SY -->
        if (onMergeClicked != null) {
            MangaActionButton(
                title = stringResource(SYMR.strings.merge),
                icon = MaterialSymbols.AutoMirroredRounded.CallMerge,
                color = MaterialTheme.colorScheme.primary, // KMK: defaultActionButtonColor
                onClick = onMergeClicked,
            )
        }
        // SY <--
    }
}

@Composable
fun ExpandableMangaDescription(
    defaultExpandState: Boolean,
    description: String?,
    tagsProvider: () -> List<String>?,
    notes: String,
    onTagSearch: (String) -> Unit,
    onCopyTagToClipboard: (tag: String) -> Unit,
    onEditNotes: () -> Unit,
    // SY -->
    searchMetadataChips: SearchMetadataChips?,
    // KUN -->
    doSearch: (query: String, global: Boolean, titleDerived: Boolean) -> Unit,
    // KUN <--
    hideEmptyDescription: Boolean = false,
    // SY <--
    modifier: Modifier = Modifier,
) {
    // KMK -->
    val uiPreferences = LocalContext.current.appGraph.uiPreferences
    val pureDarkMode = uiPreferences.themeDarkAmoled.get()
    // KMK <--
    Column(modifier = modifier) {
        // SY -->
        val (expandedState, onExpanded) = rememberSaveable {
            mutableStateOf(defaultExpandState)
        }
        // Sources with a metadata panel don't need the placeholder, and without the summary there is
        // nothing to collapse the tags with
        val showSummary = !hideEmptyDescription || !description.isNullOrBlank() || notes.isNotBlank()
        val expanded = expandedState || !showSummary
        // SY <--
        val desc =
            description.takeIf { !it.isNullOrBlank() } ?: stringResource(MR.strings.description_placeholder)

        // SY -->
        if (showSummary) {
            // SY <--
            MangaSummary(
                description = desc,
                expanded = expanded,
                notes = notes,
                onEditNotesClicked = onEditNotes,
                modifier = Modifier
                    .padding(top = 8.dp)
                    .padding(horizontal = 16.dp)
                    .clickableNoIndication { onExpanded(!expanded) },
            )
            // SY -->
        }
        // SY <--
        val tags = tagsProvider()
        if (!tags.isNullOrEmpty()) {
            Box(
                modifier = Modifier
                    .padding(top = 8.dp)
                    .padding(vertical = 12.dp)
                    .animateContentSize(animationSpec = spring())
                    .fillMaxWidth(),
            ) {
                var showMenu by remember { mutableStateOf(false) }
                var tagSelected by remember { mutableStateOf("") }
                DropdownMenu(
                    expanded = showMenu,
                    onDismissRequest = { showMenu = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(text = stringResource(MR.strings.action_search)) },
                        onClick = {
                            onTagSearch(tagSelected)
                            showMenu = false
                        },
                    )
                    // SY -->
                    DropdownMenuItem(
                        text = { Text(text = stringResource(MR.strings.action_global_search)) },
                        onClick = {
                            // KUN -->
                            doSearch(tagSelected, true, false)
                            // KUN <--
                            showMenu = false
                        },
                    )
                    // SY <--
                    DropdownMenuItem(
                        text = { Text(text = stringResource(MR.strings.action_copy_to_clipboard)) },
                        onClick = {
                            onCopyTagToClipboard(tagSelected)
                            showMenu = false
                        },
                    )
                }
                if (expanded) {
                    // SY -->
                    if (searchMetadataChips != null) {
                        NamespaceTags(
                            tags = searchMetadataChips,
                            onClick = {
                                tagSelected = it
                                showMenu = true
                            },
                            // KMK -->
                            pureDarkMode = pureDarkMode,
                            // KMK <--
                        )
                    } else {
                        // SY <--
                        FlowRow(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
                        ) {
                            tags.forEach {
                                TagsChip(
                                    modifier = DefaultTagChipModifier,
                                    text = it,
                                    onClick = {
                                        tagSelected = it
                                        showMenu = true
                                    },
                                    // KMK -->
                                    pureDarkMode = pureDarkMode,
                                    // KMK <--
                                )
                            }
                        }
                    }
                } else {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = MaterialTheme.padding.medium),
                        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
                    ) {
                        items(items = tags) {
                            TagsChip(
                                modifier = DefaultTagChipModifier,
                                text = it,
                                onClick = {
                                    tagSelected = it
                                    showMenu = true
                                },
                                // KMK -->
                                pureDarkMode = pureDarkMode,
                                // KMK <--
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MangaAndSourceTitlesLarge(
    appBarPadding: Dp,
    manga: Manga,
    source: Source,
    // KMK -->
    sourceName: String,
    // KMK <--
    isStubSource: Boolean,
    // KMK -->
    isSourceIncognito: Boolean,
    // KMK <--
    onCoverClick: () -> Unit,
    // KUN -->
    doSearch: (query: String, global: Boolean, titleDerived: Boolean) -> Unit,
    // KUN <--
    // KMK -->
    librarySearch: (query: String) -> Unit,
    onSourceClick: () -> Unit,
    onCoverLoaded: (DomainMangaCover) -> Unit,
    coverRatio: MutableFloatState,
    usePanoramaCover: Boolean = false,
    // KMK <--
    onAboutClicked: (() -> Unit)?,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, top = appBarPadding + 16.dp, end = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // KMK -->
        if (usePanoramaCover && coverRatio.floatValue <= RatioSwitchToPanorama) {
            MangaCover.Panorama(
                modifier = Modifier.fillMaxWidth(0.65f),
                data = ImageRequest.Builder(LocalContext.current)
                    .data(manga)
                    .crossfade(true)
                    .build(),
                contentDescription = stringResource(MR.strings.manga_cover),
                onClick = onCoverClick,
                // KMK -->
                onCoverLoaded = { mangaCover, result ->
                    val image = result.result.image
                    coverRatio.floatValue = image.height.toFloat() / image.width
                    onCoverLoaded(mangaCover)
                },
                // KMK <--
            )
        } else {
            // KMK <--
            MangaCover.Book(
                modifier = Modifier.fillMaxWidth(0.65f),
                data = ImageRequest.Builder(LocalContext.current)
                    .data(manga)
                    .crossfade(true)
                    .build(),
                contentDescription = stringResource(MR.strings.manga_cover),
                onClick = onCoverClick,
                // KMK -->
                onCoverLoaded = { mangaCover, result ->
                    val image = result.result.image
                    coverRatio.floatValue = image.height.toFloat() / image.width
                    onCoverLoaded(mangaCover)
                },
                // KMK <--
            )
        }
        Spacer(modifier = Modifier.height(16.dp))
        MangaContentInfo(
            title = manga.title,
            author = manga.author,
            artist = manga.artist,
            status = manga.status,
            altTitles = manga.altTitles,
            onAltTitlesClick = onAboutClicked,
            source = source,
            // KMK -->
            sourceName = sourceName,
            // KMK <--
            isStubSource = isStubSource,
            // KMK -->
            isSourceIncognito = isSourceIncognito,
            // KMK <--
            doSearch = doSearch,
            textAlign = TextAlign.Center,
            // KMK -->
            librarySearch = librarySearch,
            onSourceClick = onSourceClick,
            // KMK <--
        )
    }
}

@Composable
private fun MangaAndSourceTitlesSmall(
    appBarPadding: Dp,
    manga: Manga,
    source: Source,
    // KMK -->
    sourceName: String,
    // KMK <--
    isStubSource: Boolean,
    // KMK -->
    isSourceIncognito: Boolean,
    // KMK <--
    onCoverClick: () -> Unit,
    // KUN -->
    doSearch: (query: String, global: Boolean, titleDerived: Boolean) -> Unit,
    // KUN <--
    // KMK -->
    librarySearch: (query: String) -> Unit,
    onSourceClick: () -> Unit,
    onCoverLoaded: (DomainMangaCover) -> Unit,
    coverRatio: MutableFloatState,
    usePanoramaCover: Boolean = false,
    topAlignCover: Boolean = false,
    // KMK <--
    onAboutClicked: (() -> Unit)?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, top = appBarPadding + 16.dp, end = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = if (topAlignCover) Alignment.Top else Alignment.CenterVertically,
    ) {
        // KMK -->
        if (usePanoramaCover && coverRatio.floatValue <= RatioSwitchToPanorama) {
            MangaCover.Panorama(
                modifier = Modifier
                    .sizeIn(maxHeight = 100.dp)
                    // KMK -->
                    .align(if (topAlignCover) Alignment.Top else Alignment.CenterVertically),
                // KMK <--
                data = ImageRequest.Builder(LocalContext.current)
                    .data(manga)
                    .crossfade(true)
                    .build(),
                contentDescription = stringResource(MR.strings.manga_cover),
                onClick = onCoverClick,
                // KMK -->
                onCoverLoaded = { mangaCover, result ->
                    val image = result.result.image
                    coverRatio.floatValue = image.height.toFloat() / image.width
                    onCoverLoaded(mangaCover)
                },
                // KMK <--
            )
        } else {
            // KMK <--
            MangaCover.Book(
                modifier = Modifier
                    .sizeIn(maxWidth = 100.dp)
                    // KMK -->
                    .align(if (topAlignCover) Alignment.Top else Alignment.CenterVertically),
                // KMK <--
                data = ImageRequest.Builder(LocalContext.current)
                    .data(manga)
                    .crossfade(true)
                    .build(),
                contentDescription = stringResource(MR.strings.manga_cover),
                onClick = onCoverClick,
                // KMK -->
                onCoverLoaded = { mangaCover, result ->
                    val image = result.result.image
                    coverRatio.floatValue = image.height.toFloat() / image.width
                    onCoverLoaded(mangaCover)
                },
                // KMK <--
            )
        }
        Column(
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            MangaContentInfo(
                title = manga.title,
                author = manga.author,
                artist = manga.artist,
                status = manga.status,
                altTitles = manga.altTitles,
                onAltTitlesClick = onAboutClicked,
                source = source,
                // KMK -->
                sourceName = sourceName,
                // KMK <--
                isStubSource = isStubSource,
                // KMK -->
                isSourceIncognito = isSourceIncognito,
                // KMK <--
                doSearch = doSearch,
                // KMK -->
                librarySearch = librarySearch,
                onSourceClick = onSourceClick,
                // KMK <--
            )
        }
    }
}

@Suppress("UnusedReceiverParameter")
@Composable
private fun ColumnScope.MangaContentInfo(
    title: String,
    author: String?,
    artist: String?,
    status: MangaStatus,
    altTitles: List<String>,
    onAltTitlesClick: (() -> Unit)?,
    source: Source,
    // KMK -->
    sourceName: String,
    // KMK <--
    isStubSource: Boolean,
    // KMK -->
    isSourceIncognito: Boolean,
    // KMK <--
    // KUN -->
    doSearch: (query: String, global: Boolean, titleDerived: Boolean) -> Unit,
    // KUN <--
    textAlign: TextAlign? = LocalTextStyle.current.textAlign,
    // KMK -->
    librarySearch: (query: String) -> Unit,
    onSourceClick: () -> Unit,
    // KMK <--
) {
    val context = LocalContext.current
    // KMK -->
    var showMenu by remember { mutableStateOf(false) }
    var tagSelected by remember { mutableStateOf("") }
    var searchSelected by remember { mutableStateOf("") }
    // KUN -->
    var filteredTitle by remember { mutableStateOf("") }
    val copyableFilteredTitle = TitleFilterUi.copyableFilteredTitle(title, filteredTitle)
    // KUN <--
    DropdownMenu(
        expanded = showMenu,
        onDismissRequest = { showMenu = false },
    ) {
        DropdownMenuItem(
            text = { Text(text = stringResource(KMR.strings.action_library_search)) },
            onClick = {
                // KUN -->
                librarySearch(
                    TitleFilterUi.librarySearchQuery(
                        selectedQuery = searchSelected,
                        title = title,
                        sourceId = source.id,
                        preferences = context.appGraph.titleFilterPreferences,
                    ),
                )
                // KUN <--
                showMenu = false
            },
        )
        DropdownMenuItem(
            text = { Text(text = stringResource(MR.strings.action_global_search)) },
            onClick = {
                // KUN -->
                doSearch(searchSelected, true, searchSelected == title)
                // KUN <--
                showMenu = false
            },
        )
        DropdownMenuItem(
            text = { Text(text = stringResource(MR.strings.action_copy_to_clipboard)) },
            onClick = {
                context.copyToClipboard(
                    tagSelected,
                    tagSelected,
                )
                showMenu = false
            },
        )
        // KUN -->
        if (tagSelected == title && copyableFilteredTitle != null) {
            DropdownMenuItem(
                text = { Text(text = stringResource(KMR.strings.action_copy_filtered_title)) },
                onClick = {
                    context.copyToClipboard(
                        copyableFilteredTitle,
                        copyableFilteredTitle,
                    )
                    showMenu = false
                },
            )
        }
        // KUN <--
    }
    // KMK <--
    Text(
        text = title.ifBlank { stringResource(MR.strings.unknown_title) },
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.clickableNoIndication(
            onLongClick = {
                if (title.isNotBlank()) {
                    // KMK -->
                    tagSelected = title
                    searchSelected = title
                    // KUN -->
                    filteredTitle = TitleFilterUi.filteredTitle(
                        title = title,
                        sourceId = source.id,
                        preferences = context.appGraph.titleFilterPreferences,
                    )
                    // KUN <--
                    showMenu = true
                    // KMK <--
                }
            },
            // KUN -->
            onClick = { if (title.isNotBlank()) doSearch(title, true, true) },
            // KUN <--
        ),
        textAlign = textAlign,
    )

    if (altTitles.isNotEmpty()) {
        Row(
            modifier = Modifier
                .secondaryItemAlpha()
                .then(
                    if (onAltTitlesClick != null) {
                        Modifier.clickable(onClick = onAltTitlesClick)
                    } else {
                        Modifier
                    },
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = altTitles.joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                overflow = TextOverflow.Ellipsis,
                maxLines = 1,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (onAltTitlesClick != null) {
                Icon(
                    imageVector = MaterialSymbols.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }

    Spacer(modifier = Modifier.height(2.dp))

    Row(
        modifier = Modifier.secondaryItemAlpha(),
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = MaterialSymbols.Rounded.Person,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = author?.takeIf { it.isNotBlank() }
                ?: stringResource(MR.strings.unknown_author),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier
                .clickableNoIndication(
                    onLongClick = {
                        if (!author.isNullOrBlank()) {
                            // KMK -->
                            tagSelected = author
                            searchSelected = author
                            showMenu = true
                            // KMK <--
                        }
                    },
                    // KUN -->
                    onClick = { if (!author.isNullOrBlank()) doSearch(author, true, false) },
                    // KUN <--
                ),
            textAlign = textAlign,
        )
    }

    if (!artist.isNullOrBlank() && author != artist) {
        Row(
            modifier = Modifier.secondaryItemAlpha(),
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = MaterialSymbols.RoundedFilled.Brush,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = artist,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier
                    .clickableNoIndication(
                        onLongClick = {
                            // KMK -->
                            tagSelected = artist
                            searchSelected = artist
                            showMenu = true
                            // KMK <--
                        },
                        // KUN -->
                        onClick = { doSearch(artist, true, false) },
                        // KUN <--
                    ),
                textAlign = textAlign,
            )
        }
    }

    Spacer(modifier = Modifier.height(2.dp))

    Row(
        modifier = Modifier.secondaryItemAlpha(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = when (status) {
                MangaStatus.Ongoing -> MaterialSymbols.Rounded.Schedule
                MangaStatus.Completed -> MaterialSymbols.Rounded.DoneAll
                MangaStatus.Licensed -> MaterialSymbols.Rounded.AttachMoney
                MangaStatus.PublishingFinished -> MaterialSymbols.Rounded.Check
                MangaStatus.Cancelled -> MaterialSymbols.Rounded.Close
                MangaStatus.OnHiatus -> MaterialSymbols.RoundedFilled.Pause
                MangaStatus.Dropped -> MaterialSymbols.Rounded.UpdateDisabled
                MangaStatus.Upcoming -> MaterialSymbols.Rounded.HourglassEmpty
                else -> MaterialSymbols.Rounded.Block
            },
            contentDescription = null,
            modifier = Modifier
                .padding(end = 4.dp)
                .size(16.dp),
        )
        ProvideTextStyle(MaterialTheme.typography.bodyMedium) {
            Text(
                text = when (status) {
                    MangaStatus.Ongoing -> stringResource(MR.strings.ongoing)
                    MangaStatus.Completed -> stringResource(MR.strings.completed)
                    MangaStatus.Licensed -> stringResource(MR.strings.licensed)
                    MangaStatus.PublishingFinished -> stringResource(MR.strings.publishing_finished)
                    MangaStatus.Cancelled -> stringResource(MR.strings.cancelled)
                    MangaStatus.OnHiatus -> stringResource(MR.strings.on_hiatus)
                    MangaStatus.Dropped -> stringResource(MR.strings.dropped)
                    MangaStatus.Upcoming -> stringResource(MR.strings.upcoming)
                    else -> stringResource(MR.strings.unknown)
                },
                overflow = TextOverflow.Ellipsis,
                maxLines = 1,
            )
            // KMK -->
            if (isSourceIncognito) {
                DotSeparatorText()
                Icon(
                    painter = rememberVectorPainter(ImageVector.vectorResource(R.drawable.ic_glasses_with_hat_24dp)),
                    contentDescription = stringResource(MR.strings.pref_incognito_mode),
                    modifier = Modifier
                        .padding(end = 4.dp)
                        .size(16.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            // KMK <--
            DotSeparatorText()
            if (isStubSource) {
                Icon(
                    imageVector = MaterialSymbols.RoundedFilled.Warning,
                    contentDescription = null,
                    modifier = Modifier
                        .padding(end = 4.dp)
                        .size(16.dp),
                    tint = MaterialTheme.colorScheme.error,
                )
            }
            Text(
                text = sourceName,
                modifier = Modifier.clickableNoIndication(
                    // KMK -->
                    onLongClick = {
                        tagSelected = sourceName
                        searchSelected = source.query()
                        showMenu = true
                    },
                    onClick = {
                        onSourceClick()
                    },
                    // KMK <--
                ),
                overflow = TextOverflow.Ellipsis,
                maxLines = 1,
            )
        }
    }
}

@Composable
fun MangaAboutCard(
    manga: Manga,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val rating = manga.rating
    val contentRating = manga.contentRating
    val originalLanguage = manga.originalLanguage?.takeIf { originalTag ->
        val entryLanguage = manga.language
        entryLanguage == null || !isSameLanguage(entryLanguage, originalTag)
    }
    Row(
        modifier = modifier
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(onClick = onClick)
            .padding(start = 16.dp, top = 12.dp, end = 8.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (rating != null) {
            RatingStars(fraction = rating.fraction)
            Text(text = formatRatingScore(rating), style = MaterialTheme.typography.titleSmall)
        }
        if (contentRating != null) {
            Pill(text = stringResource(contentRating.label))
        }
        if (rating == null && contentRating == null && originalLanguage == null) {
            Text(
                text = stringResource(MR.strings.manga_about),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.secondaryItemAlpha(),
            )
        }
        val showLanguageFirst = rating == null && contentRating == null
        if (originalLanguage != null && showLanguageFirst) {
            OriginalLanguageLabel(originalLanguage)
        }
        Spacer(modifier = Modifier.weight(1f))
        if (originalLanguage != null && !showLanguageFirst) {
            OriginalLanguageLabel(originalLanguage)
        }
        Icon(
            imageVector = MaterialSymbols.Rounded.KeyboardArrowRight,
            contentDescription = null,
            modifier = Modifier.size(24.dp),
        )
    }
}

@Composable
private fun OriginalLanguageLabel(tag: String) {
    Row(
        modifier = Modifier.secondaryItemAlpha(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MangaInfoIcon(MaterialSymbols.Rounded.Translate)
        Text(
            text = languageDisplayName(tag),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
        )
    }
}

@Composable
private fun RatingStars(fraction: Float) {
    val starColor = MaterialTheme.colorScheme.primary
    Row {
        repeat(5) { starIndex ->
            val exactFill = fraction * 5 - starIndex
            val filledQuarters = (exactFill * 4)
                .roundToInt()
                .coerceIn(0, 4)
            val fill = filledQuarters / 4f
            Box {
                StarIcon(tint = starColor.copy(alpha = 0.25f))
                if (fill > 0f) {
                    StarIcon(
                        tint = starColor,
                        modifier = Modifier.drawWithContent {
                            val fillEdge = size.width * (STAR_START + fill * (STAR_END - STAR_START))
                            clipRect(right = fillEdge) { this@drawWithContent.drawContent() }
                        },
                    )
                }
            }
        }
    }
}

private const val STAR_START = 140f / 960f
private const val STAR_END = 820f / 960f

@Composable
private fun StarIcon(tint: Color, modifier: Modifier = Modifier) {
    Icon(
        imageVector = MaterialSymbols.RoundedFilled.Star,
        contentDescription = null,
        tint = tint,
        modifier = modifier.size(18.dp),
    )
}

@Composable
private fun MangaInfoIcon(icon: ImageVector) {
    Icon(
        imageVector = icon,
        contentDescription = null,
        modifier = Modifier
            .padding(end = 4.dp)
            .size(16.dp),
    )
}

private fun Source.query(): String {
    // KUN -->
    val langPart = if (legacyLang.isNotBlank()) " lang:$legacyLang" else ""
    return """src:"$name"$langPart""".takeIf { name.isNotBlank() } ?: "srcid:$id"
    // KUN <--
}

@Composable
private fun descriptionAnnotator(loadImages: Boolean, linkStyle: SpanStyle) = remember(loadImages, linkStyle) {
    markdownAnnotator(
        annotate = { content, child ->
            if (!loadImages && child.type == MarkdownElementTypes.IMAGE) {
                val inlineLink = child.findChildOfType(MarkdownElementTypes.INLINE_LINK)

                val url = inlineLink?.findChildOfType(MarkdownElementTypes.LINK_DESTINATION)
                    ?.getUnescapedTextInNode(content)
                    ?: inlineLink?.findChildOfType(MarkdownElementTypes.AUTOLINK)
                        ?.findChildOfType(MarkdownTokenTypes.AUTOLINK)
                        ?.getUnescapedTextInNode(content)
                    ?: return@markdownAnnotator false

                val textNode = inlineLink?.findChildOfType(MarkdownElementTypes.LINK_TITLE)
                    ?: inlineLink?.findChildOfType(MarkdownElementTypes.LINK_TEXT)
                val altText = textNode?.findChildOfType(MarkdownTokenTypes.TEXT)
                    ?.getUnescapedTextInNode(content).orEmpty()

                withLink(LinkAnnotation.Url(url = url)) {
                    pushStyle(linkStyle)
                    appendInlineContent(MARKDOWN_INLINE_IMAGE_TAG)
                    append(altText)
                    pop()
                }

                return@markdownAnnotator true
            }

            if (child.type in DISALLOWED_MARKDOWN_TYPES) {
                append(content.substring(child.startOffset, child.endOffset))
                return@markdownAnnotator true
            }

            false
        },
        config = markdownAnnotatorConfig(
            eolAsNewLine = true,
        ),
    )
}

@Composable
private fun MangaSummary(
    description: String,
    notes: String,
    expanded: Boolean,
    onEditNotesClicked: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val preferences = remember { context.appGraph.uiPreferences }
    val loadImages = remember { preferences.imagesInDescription.get() }
    val animProgress by animateFloatAsState(
        targetValue = if (expanded) 1f else 0f,
        label = "summary",
    )
    var infoHeight by remember { mutableIntStateOf(0) }
    Layout(
        modifier = modifier.clipToBounds(),
        contents = listOf(
            {
                // shrunk: calculate minimum size when shrunk
                Text(
                    // Shows at least 3 lines if no notes
                    // when there are notes show 6
                    text = if (notes.isBlank()) "\n\n" else "\n\n\n\n\n",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            {
                // actual: the actual displayed content
                Column(
                    modifier = Modifier.onSizeChanged { size ->
                        infoHeight = size.height
                    },
                ) {
                    MangaNotesSection(
                        content = notes,
                        expanded = expanded,
                        onEditNotes = onEditNotesClicked,
                    )
                    SelectionContainer {
                        MarkdownRender(
                            content = description,
                            modifier = Modifier.secondaryItemAlpha(),
                            annotator = descriptionAnnotator(
                                loadImages = loadImages,
                                linkStyle = getMarkdownLinkStyle().toSpanStyle(),
                            ),
                            loadImages = loadImages,
                        )
                    }
                }
            },
            {
                // scrim
                val colors = listOf(Color.Transparent, MaterialTheme.colorScheme.background)
                Box(
                    modifier = Modifier.background(Brush.verticalGradient(colors = colors)),
                    contentAlignment = Alignment.Center,
                ) {
                    val image = AnimatedImageVector.animatedVectorResource(R.drawable.animated_caret_flip)
                    Icon(
                        painter = rememberAnimatedVectorPainter(image, !expanded),
                        contentDescription = stringResource(
                            if (expanded) MR.strings.manga_info_collapse else MR.strings.manga_info_expand,
                        ),
                        // KMK -->
                        tint = MaterialTheme.colorScheme.primary, // KMK: onBackground
                        // KMK <--
                        modifier = Modifier.background(Brush.radialGradient(colors = colors.asReversed())),
                    )
                }
            },
        ),
    ) { (shrunk, actual, scrim), constraints ->
        val shrunkHeight = shrunk.single()
            .measure(constraints)
            .height
        val heightDelta = infoHeight - shrunkHeight
        val scrimHeight = 24.dp.roundToPx()

        val actualPlaceable = actual.single()
            .measure(constraints)
        val scrimPlaceable = scrim.single()
            .measure(Constraints.fixed(width = constraints.maxWidth, height = scrimHeight))

        val currentHeight = shrunkHeight + ((heightDelta + scrimHeight) * animProgress).roundToInt()
        layout(constraints.maxWidth, currentHeight) {
            actualPlaceable.place(0, 0)

            val scrimY = currentHeight - scrimHeight
            scrimPlaceable.place(0, scrimY)
        }
    }
}

private val BannerHeight = 120.dp

private val DefaultTagChipModifier = Modifier.padding(vertical = 4.dp)

@Composable
private fun RowScope.MangaActionButton(
    title: String,
    icon: ImageVector,
    color: Color,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.weight(1f),
        onLongClick = onLongClick,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = title,
                color = color,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
            )
        }
    }
}
