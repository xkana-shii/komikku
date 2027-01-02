package tachiyomi.data.chapter

import kotlinx.serialization.json.JsonObject
import mihon.core.common.MangaOrdinal
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterStats
import tachiyomi.domain.chapter.model.ChapterThumbnail
import tachiyomi.domain.chapter.model.ContentAccess
import kotlin.time.Instant

object ChapterMapper {
    fun mapChapter(
        id: Long,
        mangaId: Long,
        remoteUrl: String,
        remoteName: String,
        remoteScanlators: List<String>,
        remoteVolume: MangaOrdinal?,
        remoteNumber: MangaOrdinal?,
        remoteDateUpload: Instant?,
        remoteOrder: Long,
        remoteMemo: JsonObject,
        remoteLanguage: String?,
        remoteContentAccess: Long,
        remoteUnlockAt: Instant?,
        remoteNote: String?,
        remoteThumbnail: ChapterThumbnail?,
        remoteStats: ChapterStats,
        remoteHasMusic: Boolean,
        userRead: Boolean,
        userBookmark: Boolean,
        userLastPageRead: Int,
        stateDateFetch: Instant,
        lastModifiedAt: Long,
        version: Long,
        @Suppress("UNUSED_PARAMETER")
        isSyncing: Long,
        // KNS -->
        userBookmarkColor: Long,
        // KNS <--
    ): Chapter = Chapter(
        id = id,
        mangaId = mangaId,
        read = userRead,
        bookmark = userBookmark,
        lastPageRead = userLastPageRead,
        dateFetch = stateDateFetch,
        sourceOrder = remoteOrder,
        url = remoteUrl,
        name = remoteName,
        dateUpload = remoteDateUpload,
        volume = remoteVolume,
        number = remoteNumber,
        scanlators = remoteScanlators,
        language = remoteLanguage,
        contentAccess = ContentAccess.of(remoteContentAccess.toInt(), remoteUnlockAt),
        note = remoteNote,
        thumbnail = remoteThumbnail,
        stats = remoteStats,
        hasMusic = remoteHasMusic,
        lastModifiedAt = lastModifiedAt,
        version = version,
        memo = remoteMemo,
        // KNS -->
        bookmarkColor = userBookmarkColor.toInt(),
        // KNS <--
    )
}
