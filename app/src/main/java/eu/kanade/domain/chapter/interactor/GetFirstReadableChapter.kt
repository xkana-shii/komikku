// KNS -->
package eu.kanade.domain.chapter.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.download.DownloadManager
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import kotlin.time.Clock

/**
 * The first of some chapters that isn't locked by its source, or is downloaded. The chapters of a merged entry
 * belong to different entries, so each one's download is looked up under its own.
 */
@Inject
class GetFirstReadableChapter(
    private val getManga: GetManga,
    private val downloadManager: DownloadManager,
) {
    suspend fun await(chapters: List<Chapter>): Chapter? {
        val now = Clock.System.now()
        val owners = mutableMapOf<Long, Manga?>()
        for (chapter in chapters) {
            if (!chapter.contentAccess.isLockedAt(now)) return chapter
            val owner = owners.getOrPut(chapter.mangaId) { getManga.await(chapter.mangaId) } ?: continue
            if (downloadManager.isChapterReadable(chapter, owner, now)) return chapter
        }
        return null
    }
}
// KNS <--
