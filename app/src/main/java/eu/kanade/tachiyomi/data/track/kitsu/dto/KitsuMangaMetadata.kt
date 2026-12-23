package eu.kanade.tachiyomi.data.track.kitsu.dto

import kotlinx.serialization.Serializable

@Serializable
data class KitsuMangaMetadata(
    val data: KitsuMangaMetadataData,
)

@Serializable
data class KitsuMangaMetadataData(
    val findLibraryEntryById: KitsuMangaMetadataById,
)

@Serializable
data class KitsuMangaMetadataById(
    val media: KitsuMangaMetadataMedia,
)

@Serializable
data class KitsuMangaMetadataMedia(
    val id: String,
    val titles: KitsuMangaTitle,
    val posterImage: KitsuMangaCover,
    val description: KitsuMangaDescription,
    val staff: KitsuMangaMetadataStaff,
    // KNS -->
    /** Out of 100. */
    val averageRating: Double? = null,
    // KNS <--
)

@Serializable
data class KitsuMangaTitle(
    val preferred: String,
    // KNS -->
    val canonical: String? = null,
    val original: String? = null,
    val romanized: String? = null,
    val translated: String? = null,
    val alternatives: List<String>? = null,
    // KNS <--
)

@Serializable
data class KitsuMangaCover(
    val original: KitsuMangaCoverUrl,
)

@Serializable
data class KitsuMangaCoverUrl(
    val url: String,
)

@Serializable
data class KitsuMangaDescription(
    val en: String?,
)

@Serializable
data class KitsuMangaMetadataStaff(
    val nodes: List<KitsuMangaMetadataStaffNode>,
)

@Serializable
data class KitsuMangaMetadataStaffNode(
    val role: String,
    val person: KitsuMangaMetadataStaffPerson,
)

@Serializable
data class KitsuMangaMetadataStaffPerson(
    val name: String,
)
