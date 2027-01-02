package eu.kanade.presentation.history.components

import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import mihon.core.common.MangaOrdinal
import tachiyomi.domain.chapter.model.ContentAccess
import tachiyomi.domain.history.model.HistoryWithRelations
import kotlin.time.Instant

internal class HistoryWithRelationsProvider : PreviewParameterProvider<HistoryWithRelations> {

    private val simple = HistoryWithRelations(
        id = 1L,
        chapterId = 2L,
        mangaId = 3L,
        // SY -->
        ogTitle = "Test Title",
        // SY <--
        chapterVolume = MangaOrdinal.parse("2"),
        chapterNumber = MangaOrdinal.parse("10.2"),
        chapterLanguage = null,
        // KNS -->
        contentAccess = ContentAccess.Open,
        // KNS <--
        // KMK -->
        read = true,
        lastPageRead = 5,
        totalCountCalculated = 5L,
        readCountCalculated = 3L,
        // KMK <--
        readAt = Instant.fromEpochMilliseconds(1697247357L),
        readDuration = 123L,
        coverData = tachiyomi.domain.manga.model.MangaCover(
            mangaId = 3L,
            sourceId = 4L,
            isMangaFavorite = false,
            ogUrl = "https://example.com/cover.png",
            lastModified = Instant.fromEpochMilliseconds(5L),
        ),
    )

    private val historyWithoutReadAt = HistoryWithRelations(
        id = 1L,
        chapterId = 2L,
        mangaId = 3L,
        // SY -->
        ogTitle = "Test Title",
        // SY <--
        chapterVolume = MangaOrdinal.parse("2"),
        chapterNumber = MangaOrdinal.parse("10.2"),
        chapterLanguage = null,
        // KNS -->
        contentAccess = ContentAccess.Open,
        // KNS <--
        // KMK -->
        read = false,
        lastPageRead = 5,
        totalCountCalculated = 5L,
        readCountCalculated = 3L,
        // KMK <--
        readAt = null,
        readDuration = 123L,
        coverData = tachiyomi.domain.manga.model.MangaCover(
            mangaId = 3L,
            sourceId = 4L,
            isMangaFavorite = false,
            ogUrl = "https://example.com/cover.png",
            lastModified = Instant.fromEpochMilliseconds(5L),
        ),
    )

    private val historyWithoutChapterNumber = HistoryWithRelations(
        id = 1L,
        chapterId = 2L,
        mangaId = 3L,
        // SY -->
        ogTitle = "Test Title",
        // SY <--
        chapterVolume = null,
        chapterNumber = null,
        chapterLanguage = "en",
        // KNS -->
        contentAccess = ContentAccess.Locked,
        // KNS <--
        // KMK -->
        read = true,
        lastPageRead = 5,
        totalCountCalculated = 5L,
        readCountCalculated = 3L,
        // KMK <--
        readAt = Instant.fromEpochMilliseconds(1697247357L),
        readDuration = 123L,
        coverData = tachiyomi.domain.manga.model.MangaCover(
            mangaId = 3L,
            sourceId = 4L,
            isMangaFavorite = false,
            ogUrl = "https://example.com/cover.png",
            lastModified = Instant.fromEpochMilliseconds(5L),
        ),
    )

    override val values: Sequence<HistoryWithRelations>
        get() = sequenceOf(simple, historyWithoutReadAt, historyWithoutChapterNumber)
}
