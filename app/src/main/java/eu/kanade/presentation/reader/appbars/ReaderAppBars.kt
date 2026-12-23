package eu.kanade.presentation.reader.appbars

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.reader.components.AutoScrollControls
import eu.kanade.presentation.reader.components.ChapterNavigator
import eu.kanade.presentation.reader.components.ChapterNavigatorType
import eu.kanade.tachiyomi.ui.reader.setting.ReaderOrientation
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import mihon.presentation.core.util.isTabletUi
import tachiyomi.domain.chapter.model.BookmarkColor
import tachiyomi.presentation.core.components.material.padding

private val readerBarsSlideAnimationSpec = tween<IntOffset>(200)
private val readerBarsFadeAnimationSpec = tween<Float>(150)

@Composable
fun ReaderAppBars(
    visible: Boolean,

    mangaTitle: String?,
    chapterTitle: String?,
    navigateUp: () -> Unit,
    onClickTopAppBar: () -> Unit,
    bookmarked: Boolean,
    onToggleBookmarked: () -> Unit,
    playMusic: Boolean?,
    onTogglePlayMusic: () -> Unit,
    // KNS -->
    bookmarkColor: Int,
    onBookmarkColorSelected: (BookmarkColor) -> Unit,
    // KNS <--
    onOpenInWebView: (() -> Unit)?,
    onOpenInBrowser: (() -> Unit)?,
    onShare: (() -> Unit)?,

    chapterNavigatorType: ChapterNavigatorType,
    verticalNavigatorHeight: Float,
    onNextChapter: () -> Unit,
    enabledNext: Boolean,
    onPreviousChapter: () -> Unit,
    enabledPrevious: Boolean,
    currentPage: Int,
    totalPages: Int,
    onPageIndexChange: (Int) -> Unit,
    onPageIndexChangeFinished: () -> Unit,

    showAutoScrollControls: Boolean,
    onAutoScrollFaster: () -> Unit,
    onStartAutoScroll: () -> Unit,
    onAutoScrollSlower: () -> Unit,

    readingMode: ReadingMode,
    onClickReadingMode: () -> Unit,
    orientation: ReaderOrientation,
    onClickOrientation: () -> Unit,
    cropEnabled: Boolean,
    onClickCropBorder: () -> Unit,
    onClickSettings: () -> Unit,
    // SY -->
    onClickRetryAll: () -> Unit,
    onClickBoostPage: () -> Unit,
    currentPageText: String,
    enabledButtons: Set<String>,
    currentReadingMode: ReadingMode,
    dualPageSplitEnabled: Boolean,
    doublePages: Boolean,
    onClickChapterList: () -> Unit,
    onClickPageLayout: () -> Unit,
    onClickShiftPage: () -> Unit,
    // SY <--
) {
    val backgroundColor = MaterialTheme.colorScheme
        .surfaceColorAtElevation(3.dp)
        .copy(alpha = if (isSystemInDarkTheme()) 0.9f else 0.95f)

    // KMK -->
    // Keeps the chapter navigator and ExhUtils clear of side system navigation buttons and display cutouts
    // (e.g. in landscape)
    val navigatorInsets = WindowInsets.navigationBars.union(WindowInsets.displayCutout)
    // KMK <--

    Column(modifier = Modifier.fillMaxHeight()) {
        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(readerBarsSlideAnimationSpec) { -it } + fadeIn(readerBarsFadeAnimationSpec),
            exit = slideOutVertically(readerBarsSlideAnimationSpec) { -it } + fadeOut(readerBarsFadeAnimationSpec),
        ) {
            // SY -->
            Column {
                // SY <--
                ReaderTopBar(
                    modifier = Modifier
                        .background(backgroundColor)
                        .clickable(onClick = onClickTopAppBar),
                    mangaTitle = mangaTitle,
                    chapterTitle = chapterTitle,
                    navigateUp = navigateUp,
                    playMusic = playMusic,
                    onTogglePlayMusic = onTogglePlayMusic,
                    // SY -->
                    onOpenInWebView = null, // onOpenInWebView,
                    onOpenInBrowser = null, // onOpenInBrowser,
                    onShare = null, // onShare,
                    // SY <--
                )
                // SY -->
                // KNS --> the previous personal fork's action row: bookmark, retry all, boost page
                ExhUtils(
                    backgroundColor = backgroundColor,
                    onClickRetryAll = onClickRetryAll,
                    onClickBoostPage = onClickBoostPage,
                    bookmarked = bookmarked,
                    bookmarkColor = bookmarkColor,
                    onToggleBookmarked = onToggleBookmarked,
                    onBookmarkColorSelected = onBookmarkColorSelected,
                    // KNS --> Keep the fork's action row clear of side system bars and cutouts.
                    windowInsets = navigatorInsets.only(WindowInsetsSides.Horizontal),
                    // KNS <--
                )
                // KNS <--
            }
            // SY <--
        }

        if (!chapterNavigatorType.isHorizontal()) {
            val sliderOnLeft = chapterNavigatorType == ChapterNavigatorType.VERTICAL_LEFT
            CompositionLocalProvider(
                LocalLayoutDirection provides if (sliderOnLeft) LayoutDirection.Ltr else LayoutDirection.Rtl,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .windowInsetsPadding(navigatorInsets.only(WindowInsetsSides.Horizontal)),
                ) {
                    AnimatedVisibility(
                        visible = visible,
                        enter = slideInHorizontally(readerBarsSlideAnimationSpec) { if (sliderOnLeft) -it else it } +
                            fadeIn(readerBarsFadeAnimationSpec),
                        exit = slideOutHorizontally(readerBarsSlideAnimationSpec) { if (sliderOnLeft) -it else it } +
                            fadeOut(readerBarsFadeAnimationSpec),
                    ) {
                        Row {
                            Spacer(modifier = Modifier.width(MaterialTheme.padding.small))
                            ChapterNavigator(
                                // KUN -->
                                // Apply the "Vertical navigator height" setting (SY #3531).
                                // Dropped when porting; matches Mihon's fix.
                                // KUN <--
                                modifier = Modifier.fillMaxHeight(verticalNavigatorHeight),
                                type = chapterNavigatorType,
                                onNextChapter = onNextChapter,
                                enabledNext = enabledNext,
                                onPreviousChapter = onPreviousChapter,
                                enabledPrevious = enabledPrevious,
                                currentPage = currentPage,
                                // SY -->
                                currentPageText = currentPageText,
                                // SY <--
                                totalPages = totalPages,
                                onPageIndexChange = onPageIndexChange,
                                onPageIndexChangeFinished = onPageIndexChangeFinished,
                            )
                        }
                    }
                    // Across from the navigator rather than in the bottom bar, which would lift its bottom off the bar
                    AnimatedVisibility(
                        visible = visible && showAutoScrollControls,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        enter = slideInVertically(readerBarsSlideAnimationSpec) { it } +
                            fadeIn(readerBarsFadeAnimationSpec),
                        exit = slideOutVertically(readerBarsSlideAnimationSpec) { it } +
                            fadeOut(readerBarsFadeAnimationSpec),
                    ) {
                        Box(contentAlignment = Alignment.BottomEnd) {
                            AutoScrollControls(
                                onFaster = onAutoScrollFaster,
                                onStart = onStartAutoScroll,
                                onSlower = onAutoScrollSlower,
                                modifier = Modifier.padding(bottom = if (isTabletUi()) 24.dp else 8.dp),
                            )
                        }
                    }
                }
            }
        } else {
            Spacer(Modifier.weight(1f))
        }

        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(readerBarsSlideAnimationSpec) { it } + fadeIn(readerBarsFadeAnimationSpec),
            exit = slideOutVertically(readerBarsSlideAnimationSpec) { it } + fadeOut(readerBarsFadeAnimationSpec),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small)) {
                if (showAutoScrollControls && chapterNavigatorType.isHorizontal()) {
                    AutoScrollControls(
                        onFaster = onAutoScrollFaster,
                        onStart = onStartAutoScroll,
                        onSlower = onAutoScrollSlower,
                        modifier = Modifier
                            .align(AbsoluteAlignment.Right)
                            .windowInsetsPadding(navigatorInsets.only(WindowInsetsSides.Right)),
                    )
                }
                if (chapterNavigatorType.isHorizontal()) {
                    ChapterNavigator(
                        modifier = Modifier.windowInsetsPadding(navigatorInsets.only(WindowInsetsSides.Horizontal)),
                        type = chapterNavigatorType,
                        onNextChapter = onNextChapter,
                        enabledNext = enabledNext,
                        onPreviousChapter = onPreviousChapter,
                        enabledPrevious = enabledPrevious,
                        currentPage = currentPage,
                        // SY -->
                        currentPageText = currentPageText,
                        // SY <--
                        totalPages = totalPages,
                        onPageIndexChange = onPageIndexChange,
                        onPageIndexChangeFinished = onPageIndexChangeFinished,
                    )
                }
                ReaderBottomBar(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(backgroundColor)
                        .padding(horizontal = MaterialTheme.padding.small)
                        .windowInsetsPadding(WindowInsets.navigationBars),
                    readingMode = readingMode,
                    onClickReadingMode = onClickReadingMode,
                    orientation = orientation,
                    onClickOrientation = onClickOrientation,
                    cropEnabled = cropEnabled,
                    onClickCropBorder = onClickCropBorder,
                    onClickSettings = onClickSettings,
                    // SY -->
                    enabledButtons = enabledButtons,
                    currentReadingMode = currentReadingMode,
                    dualPageSplitEnabled = dualPageSplitEnabled,
                    doublePages = doublePages,
                    onClickChapterList = onClickChapterList,
                    onClickWebView = onOpenInWebView,
                    onClickBrowser = onOpenInBrowser,
                    onClickShare = onShare,
                    onClickPageLayout = onClickPageLayout,
                    onClickShiftPage = onClickShiftPage,
                    // SY <--
                )
            }
        }
    }
}
