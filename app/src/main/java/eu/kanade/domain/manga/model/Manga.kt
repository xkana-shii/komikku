package eu.kanade.domain.manga.model

import android.content.Context
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.ui.reader.setting.ReaderOrientation
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import mihon.app.di.appGraph
import mihon.core.archive.CbzCrypto
import mihon.domain.manga.model.toDomain
import mihon.domain.manga.model.toSManga
import tachiyomi.core.common.preference.TriState
import tachiyomi.core.metadata.comicinfo.ComicInfo
import tachiyomi.core.metadata.comicinfo.ComicInfoPublishingStatus
import tachiyomi.core.metadata.comicinfo.toComicInfoAgeRating
import tachiyomi.core.metadata.comicinfo.toComicInfoAlternativeTitles
import tachiyomi.core.metadata.comicinfo.toComicInfoCommunityRating
import tachiyomi.core.metadata.comicinfo.toComicInfoManga
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

// TODO: move these into the domain model
val Manga.readingMode: Long
    get() = viewerFlags and ReadingMode.MASK.toLong()

val Manga.readerOrientation: Long
    get() = viewerFlags and ReaderOrientation.MASK.toLong()

val Manga.downloadedFilter: TriState
    get() {
        if (Injekt.get<Context>().appGraph.basePreferences.downloadedOnly.get()) return TriState.ENABLED_IS
        return when (downloadedFilterRaw) {
            Manga.CHAPTER_SHOW_DOWNLOADED -> TriState.ENABLED_IS
            Manga.CHAPTER_SHOW_NOT_DOWNLOADED -> TriState.ENABLED_NOT
            else -> TriState.DISABLED
        }
    }
fun Manga.chaptersFiltered(): Boolean {
    return unreadFilter != TriState.DISABLED ||
        downloadedFilter != TriState.DISABLED ||
        bookmarkedFilter != TriState.DISABLED ||
        // KNS -->
        lockedFilter != TriState.DISABLED
    // KNS <--
}

fun Manga.toSManga(): SManga = SManga.create().also {
    it.url = url
    // SY -->
    it.title = ogTitle
    it.artist = ogArtist
    it.author = ogAuthor
    it.description = ogDescription
    it.genres = ogGenre.orEmpty()
    it.status = ogStatus.toInt()
    // KMK -->
    // Hand the source's own cover URL to sources, like the other fields above. The user's custom
    // cover URL must not leak into the SManga: callers such as UpdateMangaFromRemote write
    // `thumbnail_url` back to the DB `thumbnail_url` (source) column.
    it.thumbnail_url = ogThumbnailUrl
    // KMK <--
    // SY <--
    it.altTitles = altTitles
    it.banner = banner
    it.language = language
    it.contentRating = contentRating?.toSManga()
    it.rating = rating?.toSManga()
    it.originalLanguage = originalLanguage
    it.externalLinks = externalLinks.toSManga()
    it.extraInfo = extraInfo.toSManga()
    it.trackers = trackers.toSManga()
    it.stats = stats.toSManga()
    it.readingMode = preferredReadingMode?.toSManga()
    it.initialized = initialized
    it.memo = memo
}

fun Manga.copyFrom(other: SManga): Manga {
    // SY -->
    val author = other.author ?: ogAuthor
    val artist = other.artist ?: ogArtist
    val thumbnailUrl = other.thumbnail_url ?: ogThumbnailUrl
    val description = other.description ?: ogDescription
    val genres = if (other.genres.isNotEmpty()) {
        other.genres
    } else {
        ogGenre
    }
    // SY <--
    return this.copy(
        // SY -->
        ogAuthor = author,
        ogArtist = artist,
        ogThumbnailUrl = thumbnailUrl,
        ogDescription = description,
        ogGenre = genres,
        // SY <--
        // SY -->
        ogStatus = other.status.toLong(),
        // SY <--
        altTitles = other.altTitles,
        banner = other.banner,
        language = other.language?.ifEmpty { null }?.lowercase(),
        originalLanguage = other.originalLanguage?.ifEmpty { null }?.lowercase(),
        contentRating = other.contentRating?.toDomain(),
        rating = other.rating?.toDomain(),
        preferredReadingMode = other.readingMode?.toDomain(),
        externalLinks = other.externalLinks.toDomain(),
        extraInfo = other.extraInfo.toDomain(),
        trackers = other.trackers.toDomain(),
        stats = other.stats.toDomain(),
        updateStrategy = other.update_strategy,
        initialized = other.initialized && initialized,
        memo = other.memo,
    )
}

fun Manga.hasCustomCover(coverCache: CoverCache = Injekt.get()): Boolean {
    return coverCache.hasCustomCover(id)
}

/**
 * Creates a ComicInfo instance based on the manga and chapter metadata.
 */
fun getComicInfo(
    manga: Manga,
    chapter: Chapter,
    urls: List<String>,
    categories: List<String>?,
    sourceName: String,
): ComicInfo {
    val date = chapter.dateUpload?.toLocalDateTime(TimeZone.currentSystemDefault())
    return ComicInfo(
        title = ComicInfo.Title(chapter.name),
        series = ComicInfo.Series(manga.title),
        number = chapter.number?.takeIf { chapter.isRecognizedNumber }?.let { ComicInfo.Number(it) },
        volume = chapter.volume?.takeIf { it.toIntOrNull() != null }?.let { ComicInfo.Volume(it) },
        web = ComicInfo.Web(urls.joinToString(" ")),
        languageISO = chapter.language?.let { ComicInfo.LanguageISO(it) },
        manga = manga.preferredReadingMode?.toSManga()?.toComicInfoManga(),
        ageRating = manga.contentRating?.toSManga()?.toComicInfoAgeRating(),
        communityRating = manga.rating?.toSManga()?.toComicInfoCommunityRating(),
        alternativeTitles = manga.altTitles.toComicInfoAlternativeTitles(),
        localizedSeries = null,
        note = chapter.note?.let { ComicInfo.NoteMihon(it) },
        summary = manga.description?.let { ComicInfo.Summary(it) },
        writer = manga.author?.let { ComicInfo.Writer(it) },
        penciller = manga.artist?.let { ComicInfo.Penciller(it) },
        translator = chapter.scanlators.joinToString().ifEmpty { null }?.let { ComicInfo.Translator(it) },
        genre = manga.genre?.let { ComicInfo.Genre(it.joinToString()) },
        publishingStatus = ComicInfo.PublishingStatusTachiyomi(
            ComicInfoPublishingStatus.toComicInfoValue(manga.status.code.toLong()),
        ),
        categories = categories?.let { ComicInfo.CategoriesTachiyomi(it.joinToString()) },
        source = ComicInfo.SourceMihon(sourceName),
        // SY -->
        padding = CbzCrypto.createComicInfoPadding()?.let { ComicInfo.PaddingTachiyomiSY(it) },
        // SY <--
        inker = null,
        colorist = null,
        letterer = null,
        coverArtist = null,
        tags = null,
        year = date?.year?.let { ComicInfo.Year(it) },
        month = date?.month?.number?.let { ComicInfo.Month(it) },
        day = date?.day?.let { ComicInfo.Day(it) },
    )
}
