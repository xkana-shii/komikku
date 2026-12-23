package eu.kanade.tachiyomi.util.chapter

import eu.kanade.domain.chapter.model.applyFilters
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.ui.manga.ChapterList
import exh.source.isEhBasedManga
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import kotlin.time.Clock

/**
 * Gets the next unread chapter that can be read now, with filters and sorting applied
 */
fun List<Chapter>.getNextUnread(
    manga: Manga,
    downloadedOnly: Boolean,
    downloadManager: DownloadManager,
    // SY -->
    mergedManga: Map<Long, Manga>,
    // SY <--
): Chapter? {
    // KNS -->
    val now = Clock.System.now()
    val isNext = { chapter: Chapter ->
        !chapter.read && downloadManager.isChapterReadable(chapter, mergedManga[chapter.mangaId] ?: manga, now)
    }
    // KNS <--
    return applyFilters(manga, downloadedOnly, downloadManager/* SY --> */, mergedManga/* SY <-- */).let { chapters ->
        // SY -->
        if (manga.isEhBasedManga()) {
            return@let if (manga.sortDescending()) {
                chapters.firstOrNull()?.takeUnless { it.read }
            } else {
                chapters.lastOrNull()?.takeUnless { it.read }
            }
        }
        // SY <--
        if (manga.sortDescending()) {
            chapters.findLast(isNext)
        } else {
            chapters.find(isNext)
        }
    }
}

/**
 * Gets the next unread chapter that can be read now, with filters and sorting applied
 */
fun List<ChapterList.Item>.getNextUnread(manga: Manga, downloadedOnly: Boolean): Chapter? {
    // KNS -->
    val now = Clock.System.now()
    val isNext = { item: ChapterList.Item -> !item.chapter.read && item.isReadableAt(now) }
    // KNS <--
    return applyFilters(manga, downloadedOnly).let { chapters ->
        // SY -->
        if (manga.isEhBasedManga()) {
            return@let if (manga.sortDescending()) {
                chapters.firstOrNull()?.takeUnless { it.chapter.read }
            } else {
                chapters.lastOrNull()?.takeUnless { it.chapter.read }
            }
        }
        // SY <--
        if (manga.sortDescending()) {
            chapters.findLast(isNext)
        } else {
            chapters.find(isNext)
        }
    }?.chapter
}
