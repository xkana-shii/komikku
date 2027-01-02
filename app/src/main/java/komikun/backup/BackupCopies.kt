package komikun.backup

import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga

/**
 * New mutable backup model instances for fork merge/force-push code, so callers can replace
 * fields without mutating the snapshot instances they received (including instances shared with
 * the Hitomi coalescer's fast path). Nested lists are replaced by the mutators before use; no
 * shared child is modified in place. Byte arrays and the chapter scanlator list are copied.
 */
internal fun BackupManga.copyForMutation(): BackupManga = BackupManga(
    source = source,
    url = url,
    title = title,
    artist = artist,
    author = author,
    description = description,
    genre = genre,
    status = status,
    thumbnailUrl = thumbnailUrl,
    dateAdded = dateAdded,
    viewer = viewer,
    chapters = chapters,
    categories = categories,
    tracking = tracking,
    favorite = favorite,
    chapterFlags = chapterFlags,
    viewer_flags = viewer_flags,
    history = history,
    updateStrategy = updateStrategy,
    lastModifiedAt = lastModifiedAt,
    favoriteModifiedAt = favoriteModifiedAt,
    excludedScanlators = excludedScanlators,
    includedLanguages = includedLanguages,
    version = version,
    notes = notes,
    initialized = initialized,
    memo = memo.copyOf(),
    nextUpdate = nextUpdate,
    mihonIncludedLanguages = mihonIncludedLanguages,
    altTitles = altTitles,
    banner = banner,
    language = language,
    contentRating = contentRating,
    score = score,
    readingMode = readingMode,
    votes = votes,
    originalLanguage = originalLanguage,
    externalLinks = externalLinks,
    trackers = trackers,
    views = views,
    likes = likes,
    followers = followers,
    extraInfo = extraInfo,
    mergedEntries = mergedEntries,
    flatMetadata = flatMetadata,
    customStatus = customStatus,
    customThumbnailUrl = customThumbnailUrl,
    mergeSettings = mergeSettings,
    customTitle = customTitle,
    customArtist = customArtist,
    customAuthor = customAuthor,
    customDescription = customDescription,
    customGenre = customGenre,
    customInfoIncluded = customInfoIncluded,
    mergedMangaReferencesIncluded = mergedMangaReferencesIncluded,
    // KNS -->
    scanlatorPriority = scanlatorPriority,
    blacklistedChapters = blacklistedChapters,
    scanlatorRangeRules = scanlatorRangeRules,
    smartScanlatorMergeOverride = smartScanlatorMergeOverride,
    scanlatorSettingsPresent = scanlatorSettingsPresent,
    customAltTitles = customAltTitles,
    customScore = customScore,
    // KNS <--
)

internal fun BackupChapter.copyForMutation(): BackupChapter = BackupChapter(
    url = url,
    name = name,
    scanlator = scanlator,
    read = read,
    bookmark = bookmark,
    lastPageRead = lastPageRead,
    dateFetch = dateFetch,
    dateUpload = dateUpload,
    chapterNumber = chapterNumber,
    sourceOrder = sourceOrder,
    lastModifiedAt = lastModifiedAt,
    version = version,
    memo = memo.copyOf(),
    volume = volume,
    number = number,
    scanlators = scanlators.toList(),
    language = language,
    contentAccess = contentAccess,
    note = note,
    unlockAt = unlockAt,
    thumbnailUrl = thumbnailUrl,
    thumbnailAspectRatio = thumbnailAspectRatio,
    views = views,
    likes = likes,
    hasMusic = hasMusic,
    // KNS -->
    bookmarkColor = bookmarkColor,
    fillermark = fillermark,
    // KNS <--
)

internal fun BackupCategory.copyForMutation(): BackupCategory = BackupCategory(
    name = name,
    order = order,
    id = id,
    flags = flags,
    hidden = hidden,
    version = version,
    uid = uid,
    lastModifiedAt = lastModifiedAt,
    // KNS -->
    parentId = parentId,
    trackStatus = trackStatus,
    updateInterval = updateInterval,
    parentUid = parentUid,
    dateAdded = dateAdded,
    dateModified = dateModified,
    hierarchyKnown = hierarchyKnown,
    // KNS <--
)
