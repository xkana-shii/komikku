package tachiyomi.data.history

import tachiyomi.domain.chapter.model.toChapterNumber
import tachiyomi.domain.history.model.History
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.manga.model.MangaCover
import kotlin.time.Instant

object HistoryMapper {
    fun mapHistory(
        id: Long,
        chapterId: Long,
        readAt: Instant?,
        readDuration: Long,
    ): History = History(
        id = id,
        chapterId = chapterId,
        readAt = readAt,
        readDuration = readDuration,
    )

    fun mapHistoryWithRelations(
        historyId: Long,
        mangaId: Long,
        chapterId: Long,
        title: String,
        thumbnailUrl: String?,
        sourceId: Long,
        isFavorite: Boolean,
        coverLastModified: Instant?,
        chapterNumber: String?,
        // KMK -->
        read: Boolean,
        lastPageRead: Int,
        totalCount: Double,
        readCount: Double,
        // KMK <--
        readAt: Instant?,
        readDuration: Long,
        // SY -->
        userTitle: String?,
        userThumbnailUrl: String?,
        // SY <--
    ): HistoryWithRelations = HistoryWithRelations(
        id = historyId,
        chapterId = chapterId,
        mangaId = mangaId,
        // SY -->
        ogTitle = title,
        userTitle = userTitle,
        // SY <--
        chapterNumber = chapterNumber.toChapterNumber(),
        // KMK -->
        read = read,
        lastPageRead = lastPageRead,
        totalCountCalculated = totalCount.toLong(),
        readCountCalculated = readCount.toLong(),
        // KMK <--
        readAt = readAt,
        readDuration = readDuration,
        coverData = MangaCover(
            mangaId = mangaId,
            sourceId = sourceId,
            isMangaFavorite = isFavorite,
            ogUrl = thumbnailUrl,
            userThumbnailUrl = userThumbnailUrl,
            lastModified = coverLastModified,
        ),
    )
}
