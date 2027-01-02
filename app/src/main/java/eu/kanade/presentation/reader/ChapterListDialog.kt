package eu.kanade.presentation.reader

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.unit.dp
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.presentation.components.AdaptiveSheet
import eu.kanade.presentation.manga.components.ChapterDownloadAction
import eu.kanade.presentation.manga.components.MangaChapterListItem
import eu.kanade.presentation.util.rememberNow
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.ui.reader.chapter.ReaderChapterItem
import eu.kanade.tachiyomi.ui.reader.setting.ReaderSettingsViewModel
import eu.kanade.tachiyomi.util.lang.toRelativeString
import exh.metadata.MetadataUtil
import exh.source.isEhBasedManga
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.toLocalDateTime
import mihon.app.di.appGraph
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ContentAccess
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.source.local.isLocal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.time.toJavaInstant

@Composable
fun ChapterListDialog(
    onDismissRequest: () -> Unit,
    viewModel: ReaderSettingsViewModel,
    chapters: List<ReaderChapterItem>,
    onClickChapter: (Chapter) -> Unit,
    onBookmark: (Chapter) -> Unit,
    dateRelativeTime: Boolean,
    // KMK -->
    onDownloadAction: ((Chapter, ChapterDownloadAction) -> Unit)? = null,
    // KMK <--
) {
    val manga by viewModel.mangaFlow.collectAsState()
    val context = LocalContext.current
    // KUN -->
    // Format here, where the app locale is known, instead of in the ViewModel (which only has
    // Locale.getDefault(), the system locale, and ignores the in-app language setting).
    val locale = LocalLocale.current
    val dateFormat = remember(locale) {
        UiPreferences.dateFormat(context.appGraph.uiPreferences.dateFormat.get(), locale.platformLocale)
    }
    // KUN <--
    val state = rememberLazyListState(chapters.indexOfFirst { it.isCurrent }.coerceAtLeast(0))
    val downloadManager: DownloadManager = remember { context.appGraph.downloadManager }
    val downloadQueueState by downloadManager.queueState.collectAsState()

    AdaptiveSheet(
        onDismissRequest = onDismissRequest,
    ) {
        LazyColumn(
            state = state,
            modifier = Modifier.heightIn(min = 200.dp, max = 500.dp),
            contentPadding = PaddingValues(vertical = 16.dp),
        ) {
            items(
                items = chapters,
                key = { "chapter-list-${it.chapter.id}" },
            ) { chapterItem ->
                val activeDownload = downloadQueueState.find { it.chapter.id == chapterItem.chapter.id }
                val progress = activeDownload?.let {
                    downloadManager.progressFlow()
                        .filter { it.chapter.id == chapterItem.chapter.id }
                        .map { it.progress }
                        .collectAsState(0).value
                } ?: 0
                val downloaded = if (chapterItem.manga.isLocal()) {
                    true
                } else {
                    downloadManager.isChapterDownloaded(
                        chapterItem.chapter.name,
                        chapterItem.chapter.scanlator,
                        chapterItem.chapter.url,
                        chapterItem.manga.ogTitle,
                        chapterItem.manga.source,
                    )
                }
                // KNS --> observed, so a retried failed download leaves the error state right away
                val activeStatus = activeDownload?.statusFlow?.collectAsState()?.value
                // KNS <--
                val downloadState = when {
                    activeStatus != null -> activeStatus
                    downloaded -> Download.State.DOWNLOADED
                    else -> Download.State.NOT_DOWNLOADED
                }
                // KNS -->
                val now by rememberNow(enabled = chapterItem.chapter.contentAccess is ContentAccess.Scheduled)
                // KNS <--
                MangaChapterListItem(
                    title = chapterItem.chapter.name,
                    date = chapterItem.chapter.dateUpload
                        ?.let {
                            // SY -->
                            if (manga?.isEhBasedManga() == true) {
                                MetadataUtil.EX_DATE_FORMAT
                                    .format(ZonedDateTime.ofInstant(it.toJavaInstant(), ZoneId.systemDefault()))
                            } else {
                                it.toLocalDateTime(TimeZoneContext.System.currentTimeZone())
                                    .date
                                    .toRelativeString(context, dateRelativeTime, dateFormat)
                            }
                            // SY <--
                        },
                    readProgress = null,
                    scanlator = chapterItem.chapter.scanlator,
                    language = null,
                    sourceName = null,
                    // KNS -->
                    contentAccess = chapterItem.chapter.contentAccess,
                    now = now,
                    readable = true,
                    hasMusic = chapterItem.chapter.hasMusic,
                    // KNS <--
                    // KUN -->
                    thumbnail = null,
                    cover = null,
                    thumbnailRatio = 1f,
                    // KUN <--
                    read = chapterItem.chapter.read,
                    bookmark = chapterItem.chapter.bookmark,
                    selected = false,
                    // KMK -->
                    downloadIndicatorEnabled = onDownloadAction != null,
                    // KMK <--
                    downloadStateProvider = { downloadState },
                    downloadProgressProvider = { progress },
                    chapterSwipeStartAction = LibraryPreferences.ChapterSwipeAction.ToggleBookmark,
                    chapterSwipeEndAction = LibraryPreferences.ChapterSwipeAction.ToggleBookmark,
                    onLongClick = { /*TODO*/ },
                    onClick = { onClickChapter(chapterItem.chapter) },
                    // KMK -->
                    onDownloadClick = if (onDownloadAction != null) {
                        { action -> onDownloadAction(chapterItem.chapter, action) }
                    } else {
                        null
                    },
                    // KMK <--
                    onChapterSwipe = {
                        onBookmark(chapterItem.chapter)
                    },
                    // KNS -->
                    bookmarkColor = chapterItem.chapter.bookmarkColor,
                    // KNS <--
                )
            }
        }
    }
}
