package tachiyomi.domain.manga.model

import android.annotation.SuppressLint
import androidx.compose.runtime.Immutable
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import mihon.core.common.extensions.EMPTY
import tachiyomi.core.common.preference.TriState
import java.io.ObjectStreamException
import kotlin.time.Instant
import java.io.Serializable as JavaSerializable

@SuppressLint("UnsafeOptInUsageError")
@Serializable
@Immutable
data class Manga(
    val id: Long,
    val source: Long,
    val favorite: Boolean,
    val lastUpdate: Instant?,
    val nextUpdate: LocalDate?,
    val fetchInterval: Int,
    val dateAdded: Instant?,
    val viewerFlags: Long,
    val chapterFlags: Long,
    val coverLastModified: Instant?,
    val url: String,
    // SY -->
    val ogTitle: String,
    val ogArtist: String?,
    val ogAuthor: String?,
    val ogThumbnailUrl: String?,
    val ogDescription: String?,
    val ogGenre: List<String>?,
    val ogStatus: Long,
    // SY <--
    // KNS --> the source's values; [altTitles] and [rating] apply the user's edits
    val ogAltTitles: List<String> = emptyList(),
    // KNS <--
    val banner: String? = null,
    val language: String? = null,
    val originalLanguage: String? = null,
    val contentRating: ContentRating? = null,
    // KNS -->
    val ogRating: MangaRating? = null,
    // KNS <--
    val preferredReadingMode: PreferredReadingMode? = null,
    val externalLinks: List<ExternalLink> = emptyList(),
    val extraInfo: List<ExtraInfo> = emptyList(),
    val trackers: Map<MangaTracker, String> = emptyMap(),
    val stats: MangaStats = MangaStats(),
    val updateStrategy: UpdateStrategy,
    val initialized: Boolean,
    val lastModifiedAt: Long,
    val favoriteModifiedAt: Long?,
    val version: Long,
    val notes: String,
    val memo: JsonObject,
    // SY -->
    val userTitle: String? = null,
    val userAuthor: String? = null,
    val userArtist: String? = null,
    val userThumbnailUrl: String? = null,
    val userDescription: String? = null,
    val userGenre: List<String>? = null,
    val userStatus: Long? = null,
    // SY <--
    // KNS -->
    val userAltTitles: List<String>? = null,
    /** The user's score for the entry, from 0 to 100. */
    val userScore: Int? = null,
    // KNS <--
    // KNS -->
    /** Chapter blacklist keys (see `tachiyomi.domain.chapter.service.ChapterBlacklist`). */
    val blacklistedChapters: List<String> = emptyList(),
    /** Preferred scanlators, most preferred first. */
    val scanlatorPriority: List<String> = emptyList(),
    /** Encoded `from:to:scanlator` range rules; they win over [scanlatorPriority]. */
    val scanlatorRangeRules: List<String> = emptyList(),
    /** Per-manga Smart Scanlator Merge override; null follows the global setting. */
    val smartMergeOverride: Boolean? = null,
    // KNS <--
) : JavaSerializable {

    // SY -->
    val title: String
        get() = userTitle ?: ogTitle

    val author: String?
        get() = userAuthor ?: ogAuthor

    val artist: String?
        get() = userArtist ?: ogArtist

    val thumbnailUrl: String?
        get() = userThumbnailUrl ?: ogThumbnailUrl

    val description: String?
        get() = userDescription ?: ogDescription

    val genre: List<String>?
        get() = userGenre ?: ogGenre

    val status: MangaStatus
        get() = MangaStatus.fromCode((userStatus ?: ogStatus).toInt())
    // SY <--

    // KNS -->
    val altTitles: List<String>
        get() = userAltTitles ?: ogAltTitles

    val rating: MangaRating?
        get() = userScore?.let { MangaRating(it) } ?: ogRating
    // KNS <--

    val expectedNextUpdate: LocalDate?
        get() = nextUpdate
            /* KMK -->
            Always predict release date even for Completed entries
            .takeIf { status != MangaStatus.Completed }?
             KMK <-- */

    val sorting: Long
        get() = chapterFlags and CHAPTER_SORTING_MASK

    val displayMode: Long
        get() = chapterFlags and CHAPTER_DISPLAY_MASK

    val showChapterThumbnail: Boolean
        get() = chapterFlags and CHAPTER_THUMBNAIL_MASK != 0L

    val showChapterStats: Boolean
        get() = chapterFlags and CHAPTER_STATS_MASK != 0L

    val unreadFilterRaw: Long
        get() = chapterFlags and CHAPTER_UNREAD_MASK

    val downloadedFilterRaw: Long
        get() = chapterFlags and CHAPTER_DOWNLOADED_MASK

    val bookmarkedFilterRaw: Long
        get() = chapterFlags and CHAPTER_BOOKMARKED_MASK

    val lockedFilterRaw: Long
        get() = chapterFlags and CHAPTER_LOCKED_MASK

    val unreadFilter: TriState
        get() = when (unreadFilterRaw) {
            CHAPTER_SHOW_UNREAD -> TriState.ENABLED_IS
            CHAPTER_SHOW_READ -> TriState.ENABLED_NOT
            else -> TriState.DISABLED
        }

    val bookmarkedFilter: TriState
        get() = when (bookmarkedFilterRaw) {
            CHAPTER_SHOW_BOOKMARKED -> TriState.ENABLED_IS
            CHAPTER_SHOW_NOT_BOOKMARKED -> TriState.ENABLED_NOT
            else -> TriState.DISABLED
        }

    val lockedFilter: TriState
        get() = when (lockedFilterRaw) {
            CHAPTER_SHOW_LOCKED -> TriState.ENABLED_IS
            CHAPTER_SHOW_NOT_LOCKED -> TriState.ENABLED_NOT
            else -> TriState.DISABLED
        }

    fun sortDescending(): Boolean {
        return chapterFlags and CHAPTER_SORT_DIR_MASK == CHAPTER_SORT_DESC
    }

    companion object {
        // Generic filter that does not filter anything
        const val SHOW_ALL = 0x00000000L

        const val CHAPTER_SORT_DESC = 0x00000000L
        const val CHAPTER_SORT_ASC = 0x00000001L
        const val CHAPTER_SORT_DIR_MASK = 0x00000001L

        const val CHAPTER_SHOW_UNREAD = 0x00000002L
        const val CHAPTER_SHOW_READ = 0x00000004L
        const val CHAPTER_UNREAD_MASK = 0x00000006L

        const val CHAPTER_SHOW_DOWNLOADED = 0x00000008L
        const val CHAPTER_SHOW_NOT_DOWNLOADED = 0x00000010L
        const val CHAPTER_DOWNLOADED_MASK = 0x00000018L

        const val CHAPTER_SHOW_BOOKMARKED = 0x00000020L
        const val CHAPTER_SHOW_NOT_BOOKMARKED = 0x00000040L
        const val CHAPTER_BOOKMARKED_MASK = 0x00000060L

        const val CHAPTER_SORTING_SOURCE = 0x00000000L
        const val CHAPTER_SORTING_NUMBER = 0x00000100L
        const val CHAPTER_SORTING_UPLOAD_DATE = 0x00000200L
        const val CHAPTER_SORTING_ALPHABET = 0x00000300L
        const val CHAPTER_SORTING_MASK = 0x00000300L

        const val CHAPTER_DISPLAY_NAME = 0x00000000L
        const val CHAPTER_DISPLAY_NUMBER = 0x00100000L
        const val CHAPTER_DISPLAY_MASK = 0x00100000L

        const val CHAPTER_THUMBNAIL_MASK = 0x00200000L

        const val CHAPTER_STATS_MASK = 0x00400000L

        const val CHAPTER_SHOW_LOCKED = 0x00800000L
        const val CHAPTER_SHOW_NOT_LOCKED = 0x01000000L
        const val CHAPTER_LOCKED_MASK = 0x01800000L

        /**
         * [dateAdded] of an entry added to the library before the time it was added was recorded.
         */
        val UNKNOWN_FAVORITE_AT = Instant.fromEpochMilliseconds(0)

        fun create() = Manga(
            id = -1L,
            url = "",
            // Sy -->
            ogTitle = "",
            // SY <--
            ogAltTitles = emptyList(),
            source = -1L,
            favorite = false,
            lastUpdate = null,
            nextUpdate = null,
            fetchInterval = 0,
            dateAdded = null,
            viewerFlags = 0L,
            chapterFlags = 0L,
            coverLastModified = null,
            // SY -->
            ogArtist = null,
            ogAuthor = null,
            ogThumbnailUrl = null,
            ogDescription = null,
            ogGenre = null,
            ogStatus = 0L,
            // SY <--
            banner = null,
            language = null,
            originalLanguage = null,
            contentRating = null,
            ogRating = null,
            preferredReadingMode = null,
            externalLinks = emptyList(),
            extraInfo = emptyList(),
            trackers = emptyMap(),
            stats = MangaStats(),
            updateStrategy = UpdateStrategy.ALWAYS_UPDATE,
            initialized = false,
            lastModifiedAt = 0L,
            favoriteModifiedAt = null,
            version = 0L,
            notes = "",
            memo = JsonObject.EMPTY,
        )
    }

    @Throws(ObjectStreamException::class)
    private fun writeReplace(): Any {
        return JavaToKotlinXSerializable(Json.encodeToString<Manga>(this))
    }

    class JavaToKotlinXSerializable(private val data: String) : JavaSerializable {

        @Throws(ObjectStreamException::class)
        private fun readResolve(): Any {
            return Json.decodeFromString<Manga>(data)
        }
    }
}
