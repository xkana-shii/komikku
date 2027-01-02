package eu.kanade.tachiyomi.ui.reader.loader

import android.content.Context
import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.online.all.MergedSource
import eu.kanade.tachiyomi.ui.reader.model.LockedPage
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mihon.core.archive.archiveReader
import mihon.core.archive.epubReader
import mihon.data.cache.ChapterCache
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.io.Format

/**
 * Loader used to retrieve the [PageLoader] for a given chapter.
 */
class ChapterLoader(
    private val context: Context,
    private val downloadManager: DownloadManager,
    private val downloadProvider: DownloadProvider,
    private val chapterCache: ChapterCache,
    private val appScope: CoroutineScope,
    private val canLoadAhead: () -> Boolean,
    private val isBeingRead: (ReaderChapter) -> Boolean,
    private val manga: Manga,
    private val source: Source,
    // SY -->
    private val sourceManager: SourceManager,
    private val readerPrefs: ReaderPreferences,
    private val sourcePreferences: SourcePreferences,
    private val mergedManga: Map<Long, Manga>?,
    // SY <--
) {

    /**
     * Assigns the chapter's page loader and loads the its pages. Returns immediately if the chapter
     * is already loaded. A locked chapter gets a [LockedPage] instead.
     */
    suspend fun loadChapter(chapter: ReaderChapter /* SY --> */, page: Int? = null/* SY <-- */) {
        if (chapterIsReady(chapter)) {
            return
        }

        chapter.state = ReaderChapter.State.Loading
        withContext(Dispatchers.IO) {
            try {
                val pages = if (isLocked(chapter)) {
                    listOf(LockedPage(chapter))
                } else {
                    loadPages(chapter, /* SY --> */ page /* SY <-- */)
                }
                chapter.state = ReaderChapter.State.Loaded(pages)
            } catch (e: Throwable) {
                chapter.state = ReaderChapter.State.Error(e)
                throw e
            }
        }
    }

    suspend fun loadLockedChapter(page: LockedPage) {
        val chapter = page.chapter
        val pages = withContext(Dispatchers.IO) { loadPages(chapter) }
        chapter.isLockIgnored = true
        chapter.state = ReaderChapter.State.Loaded(pages)
    }

    private suspend fun loadPages(
        chapter: ReaderChapter,
        // SY -->
        page: Int? = null,
        // SY <--
    ): List<ReaderPage> {
        logcat { "Loading pages for ${chapter.chapter.name}" }
        val loader = getPageLoader(chapter)
        chapter.pageLoader = loader

        // If the chapter is partially read, set the starting page to the last the user read
        // otherwise use the requested page. Before getPages, which starts loading from it.
        if (!chapter.chapter.read /* --> EH */ ||
            readerPrefs
                .preserveReadingPosition
                .get() ||
            page != null // <-- EH
        ) {
            chapter.requestedPage = /* SY --> */ page ?: /* SY <-- */ chapter.chapter.lastPageRead
        }

        val pages = loader.getPages()
            .onEach { it.chapter = chapter }

        if (pages.isEmpty()) {
            throw Exception(context.stringResource(MR.strings.page_list_empty_error))
        }
        return pages
    }

    /**
     * Checks [chapter] to be loaded based on present pages and loader in addition to state.
     */
    private fun chapterIsReady(chapter: ReaderChapter): Boolean {
        return chapter.state is ReaderChapter.State.Loaded && (chapter.pageLoader != null || chapter.state.isLocked)
    }

    private suspend fun isLocked(chapter: ReaderChapter): Boolean {
        return !chapter.isLockIgnored &&
            chapter.chapter.contentAccess.isLockedAt() &&
            !isDownloaded(chapter)
    }

    private suspend fun isDownloaded(chapter: ReaderChapter): Boolean {
        val dbChapter = chapter.chapter
        // KNS --> A chapter of a merged entry is downloaded under its own entry
        val merged = mergedManga?.takeIf { source is MergedSource }?.get(dbChapter.mangaId)
        val manga = merged ?: manga
        val source = merged?.let { sourceManager.get(it.source) } ?: source
        // KNS <--
        return downloadManager.isChapterDownloadedOnDisk(
            chapterName = dbChapter.name,
            chapterScanlator = dbChapter.scanlator,
            chapterUrl = dbChapter.url,
            // SY -->
            mangaTitle = manga.ogTitle,
            // SY <--
            source = source,
        )
    }

    /**
     * Returns the page loader to use for this [chapter].
     */
    private suspend fun getPageLoader(chapter: ReaderChapter): PageLoader {
        return when {
            // SY -->
            source is MergedSource -> {
                // KUN -->
                // The entry no longer carries its source, and the fork's map is nullable.
                val manga = mergedManga?.get(chapter.chapter.mangaId) ?: error("Manga for merged chapter was null")
                val source = sourceManager.get(manga.source)
                    ?: error("Source ${manga.source} was null")
                // KUN <--
                when {
                    isDownloaded(chapter) -> DownloadPageLoader(
                        context,
                        chapter = chapter,
                        manga = manga,
                        source = source,
                        downloadManager = downloadManager,
                        downloadProvider = downloadProvider,
                    )
                    source is HttpSource -> HttpPageLoader(
                        chapter,
                        source,
                        chapterCache,
                        appScope,
                        canLoadAhead,
                        { isBeingRead(chapter) },
                        readerPrefs,
                        sourcePreferences,
                    )
                    source is LocalSource -> source.getFormat(chapter.chapter.toSChapter()).let { format ->
                        when (format) {
                            is Format.Directory -> DirectoryPageLoader(format.file)
                            is Format.Archive -> ArchivePageLoader(format.file.archiveReader(context), context, readerPrefs)
                            is Format.Epub -> EpubPageLoader(format.file.epubReader(context))
                        }
                    }
                    else -> error(context.stringResource(MR.strings.loader_not_implemented_error))
                }
            }
            // SY <--
            isDownloaded(chapter) -> DownloadPageLoader(
                context,
                chapter,
                manga,
                source,
                downloadManager,
                downloadProvider,
            )
            source is HttpSource -> HttpPageLoader(
                chapter,
                source,
                chapterCache,
                appScope,
                canLoadAhead,
                { isBeingRead(chapter) },
                readerPrefs,
                sourcePreferences,
            )
            source is StubSource -> error(context.stringResource(MR.strings.source_not_installed, source.toString()))
            else -> error(context.stringResource(MR.strings.loader_not_implemented_error))
        }
    }
}
