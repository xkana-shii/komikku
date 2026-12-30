package tachiyomi.domain.chapter.model

import kotlinx.serialization.json.JsonObject
import mihon.core.common.extensions.EMPTY
import tachiyomi.domain.chapter.service.ChapterRecognition
import kotlin.time.Instant

data class Chapter(
    val id: Long,
    val mangaId: Long,
    val read: Boolean,
    val bookmark: Boolean,
    val lastPageRead: Int,
    val dateFetch: Instant,
    val sourceOrder: Long,
    val url: String,
    val name: String,
    val dateUpload: Instant?,
    val volume: String?,
    val number: String?,
    val scanlators: List<String>,
    val language: String?,
    val contentAccess: ContentAccess,
    val note: String?,
    val thumbnail: ChapterThumbnail?,
    val stats: ChapterStats,
    val hasMusic: Boolean,
    val lastModifiedAt: Long,
    val version: Long,
    val memo: JsonObject,
    // KNS -->
    /** [BookmarkColor] id; [BookmarkColor.DEFAULT_ID] for an ordinary (or no) bookmark. */
    val bookmarkColor: Int = BookmarkColor.DEFAULT_ID,
    // KNS <--
) {
    /** [number] as a double, -1 when unknown, for code that doesn't handle [number] yet. */
    val chapterNumber: Double = number.toChapterNumber()

    val scanlator: String?
        get() = scanlators.toScanlator()

    val isRecognizedNumber: Boolean
        get() = chapterNumber >= 0f

    fun copyFrom(other: Chapter): Chapter {
        return copy(
            name = other.name,
            url = other.url,
            dateUpload = other.dateUpload,
            volume = other.volume,
            number = other.number,
            scanlators = other.scanlators,
            language = other.language,
            contentAccess = other.contentAccess,
            note = other.note,
            thumbnail = other.thumbnail,
            stats = other.stats,
            hasMusic = other.hasMusic,
        )
    }

    companion object {
        // KNS -->
        /**
         * A restored chapter whose payload did not say its bookmark color (older backups, or a sync
         * server that dropped the field). Never stored: restore keeps the local color instead.
         */
        const val BOOKMARK_COLOR_UNKNOWN = -1
        // KNS <--
        const val NAN = "nan"

        val numberPattern = Regex("""-?[0-9]+(?:\.[0-9]+)?[a-z]?""")

        fun create() = Chapter(
            id = -1,
            mangaId = -1,
            read = false,
            bookmark = false,
            lastPageRead = 0,
            dateFetch = Instant.fromEpochMilliseconds(0),
            sourceOrder = 0,
            url = "",
            name = "",
            dateUpload = null,
            volume = NAN,
            number = NAN,
            scanlators = emptyList(),
            language = null,
            contentAccess = ContentAccess.Open,
            note = null,
            thumbnail = null,
            stats = ChapterStats(),
            hasMusic = false,
            lastModifiedAt = 0,
            version = 1,
            memo = JsonObject.EMPTY,
        )
    }
}

fun String?.toChapterNumber(): Double {
    return this?.takeIf(Chapter.numberPattern::matches)?.let(ChapterRecognition::toDouble) ?: -1.0
}

fun List<String>.toScanlator(): String? = joinToString().ifEmpty { null }
