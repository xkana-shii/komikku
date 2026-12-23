package tachiyomi.domain.chapter.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.interactor.SetMangaChapterFlags
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository

@Inject
class SetMangaDefaultChapterFlags(
    private val libraryPreferences: LibraryPreferences,
    private val setMangaChapterFlags: SetMangaChapterFlags,
    private val getFavorites: GetFavorites,
    // KUN -->
    private val mangaRepository: MangaRepository,
    // KUN <--
) {

    suspend fun await(manga: Manga) {
        // KUN -->
        val flags = defaultChapterFlags()
        // The caller's snapshot may predate a concurrent edit; verify the current stored flags
        // with a primary-key lookup so a stale snapshot can neither skip a needed write nor force
        // a redundant one.
        val storedFlags = mangaRepository.getMangaByIdOrNull(manga.id)?.chapterFlags ?: return
        if (storedFlags != flags) {
            setMangaChapterFlags.awaitSetFlags(listOf(manga.id), flags)
        }
        // KUN <--
    }

    suspend fun awaitAll() {
        // KUN -->
        val favorites = getFavorites.await()
        val flags = defaultChapterFlags()
        val mangaIds = favorites
            .filter { it.chapterFlags != flags }
            .map { it.id }
        if (mangaIds.isNotEmpty()) {
            setMangaChapterFlags.awaitSetFlags(mangaIds, flags)
        }
        // KUN <--
    }

    // KUN -->
    private suspend fun defaultChapterFlags(): Long = with(libraryPreferences) {
        setMangaChapterFlags.chapterFlags(
            unreadFilter = filterChapterByRead.get(),
            downloadedFilter = filterChapterByDownloaded.get(),
            bookmarkedFilter = filterChapterByBookmarked.get(),
            // KNS -->
            lockedFilter = filterChapterByLocked.get(),
            // KNS <--
            sortingMode = sortChapterBySourceOrNumber.get(),
            sortingDirection = sortChapterByAscendingOrDescending.get(),
            displayMode = displayChapterByNameOrNumber.get(),
            showChapterThumbnail = displayChapterThumbnail.get(),
            showChapterStats = displayChapterStats.get(),
        )
    }
    // KUN <--
}
