package eu.kanade.domain.manga.model

import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.ui.reader.setting.ReaderOrientation
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import mihon.core.archive.CbzCrypto
import mihon.domain.manga.model.toDomain
import mihon.domain.manga.model.toSManga
import tachiyomi.core.common.preference.TriState
import tachiyomi.core.metadata.comicinfo.ComicInfo
import tachiyomi.core.metadata.comicinfo.getComicInfo
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterStats
import tachiyomi.domain.manga.model.Manga

// TODO: move these into the domain model
val Manga.readingMode: Long
    get() = viewerFlags and ReadingMode.MASK.toLong()

val Manga.readerOrientation: Long
    get() = viewerFlags and ReaderOrientation.MASK.toLong()

fun Manga.downloadedFilter(downloadedOnly: Boolean): TriState {
    if (downloadedOnly) return TriState.ENABLED_IS
    return when (downloadedFilterRaw) {
        Manga.CHAPTER_SHOW_DOWNLOADED -> TriState.ENABLED_IS
        Manga.CHAPTER_SHOW_NOT_DOWNLOADED -> TriState.ENABLED_NOT
        else -> TriState.DISABLED
    }
}

fun Manga.chaptersFiltered(downloadedOnly: Boolean): Boolean {
    return unreadFilter != TriState.DISABLED ||
        downloadedFilter(downloadedOnly) != TriState.DISABLED ||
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
    it.altTitles = ogAltTitles
    it.banner = banner
    it.language = language
    it.contentRating = contentRating?.toSManga()
    it.rating = ogRating?.toSManga()
    it.originalLanguage = originalLanguage
    it.externalLinks = externalLinks.toSManga()
    it.extraInfo = extraInfo.toSManga()
    it.trackers = trackers.toSManga()
    it.stats = stats.toSManga()
    it.readingMode = preferredReadingMode?.toSManga()
    it.update_strategy = updateStrategy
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
        ogAltTitles = other.altTitles,
        banner = other.banner,
        language = other.language?.ifEmpty { null }?.lowercase(),
        originalLanguage = other.originalLanguage?.ifEmpty { null }?.lowercase(),
        contentRating = other.contentRating?.toDomain(),
        ogRating = other.rating?.toDomain(),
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

fun Manga.hasCustomCover(coverCache: CoverCache): Boolean {
    return coverCache.hasCustomCover(id)
}

// SY -->
fun Manga.hasCustomInfo(): Boolean {
    return userTitle != null ||
        userAuthor != null ||
        userArtist != null ||
        userThumbnailUrl != null ||
        userDescription != null ||
        userGenre != null ||
        userStatus != null ||
        // KNS -->
        userAltTitles != null ||
        userScore != null
    // KNS <--
}
// SY <--

fun Manga.getComicInfo(urls: List<String>, categories: List<String>?, sourceName: String): ComicInfo {
    return toSManga().getComicInfo().copy(
        web = urls.toComicInfoWeb(),
        seriesGroup = categories?.let { ComicInfo.SeriesGroup(it.joinToString()) },
        categories = categories?.let { ComicInfo.CategoriesTachiyomi(it.joinToString()) },
        source = ComicInfo.SourceMihon(sourceName),
        cover = thumbnailUrl?.let { ComicInfo.CoverMihon(it) },
        // SY -->
        padding = CbzCrypto.createComicInfoPadding()?.let { ComicInfo.PaddingTachiyomiSY(it) },
        // SY <--
    )
}

fun ComicInfo.forChapter(chapter: Chapter, urls: List<String>, pageCount: Int): ComicInfo {
    val date = chapter.dateUpload?.toLocalDateTime(TimeZoneContext.System.currentTimeZone())
    val volume = chapter.volume?.toString()

    return copy(
        title = ComicInfo.Title(chapter.name),
        number = chapter.number?.let { ComicInfo.Number(it.toString()) },
        volume = volume?.takeIf { it.toIntOrNull() != null }?.let { ComicInfo.Volume(it) },
        notes = chapter.note?.let { ComicInfo.Notes(it) },
        year = date?.year?.let { ComicInfo.Year(it) },
        month = date?.month?.number?.let { ComicInfo.Month(it) },
        day = date?.day?.let { ComicInfo.Day(it) },
        translator = chapter.scanlator?.let { ComicInfo.Translator(it) },
        web = urls.toComicInfoWeb(),
        pageCount = ComicInfo.PageCount(pageCount),
        languageISO = chapter.language?.let { ComicInfo.LanguageISO(it) } ?: languageISO,
        exactVolume = volume?.takeIf { it.toIntOrNull() == null }?.let { ComicInfo.VolumeMihon(it) },
        note = chapter.note?.let { ComicInfo.NoteMihon(it) },
        chapterThumbnail = chapter.thumbnail?.let { ComicInfo.ChapterThumbnailMihon(it.aspectRatio, it.url) },
        chapterStats = chapter.stats.takeIf { it != ChapterStats() }
            ?.let { ComicInfo.ChapterStatsMihon(it.views, it.likes) },
    )
}

private fun List<String>.toComicInfoWeb(): ComicInfo.Web {
    return ComicInfo.Web(distinct().joinToString(" ") { it.replace(" ", "%20") })
}
