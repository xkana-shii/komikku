package eu.kanade.tachiyomi.data.track.mangabaka.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

private val TITLE_PRIORITIES = listOf("en", "ja-Latn", "ja", "ko-Latn", "ko", "zh-Latn", "zh")
// KNS -->
private const val ROMANIZED = "Latn"
private val ORIGINAL_LANGUAGES = mapOf("manga" to "ja", "manhwa" to "ko", "manhua" to "zh")

// KNS <--
private val COMPLETED_STATUSES = setOf("completed", "cancelled")

@Serializable
data class MangaBakaItemResult(
    val data: MangaBakaItem,
)

@Serializable
data class MangaBakaSearchResult(
    val data: List<MangaBakaItem>,
)

@Serializable
data class MangaBakaItem(
    val id: Long,
    val cover: MangaBakaCover,
    val authors: List<String>?,
    val artists: List<String>?,
    val description: String?,
    val published: MangaBakaPublishData,
    // KNS --> optional: metadata autofill must not fail on a series without a status or type
    val status: String? = null,
    val type: String? = null,
    @SerialName("original_language")
    val originalLanguage: String? = null,
    // KNS <--
    val rating: Double?,
    val titles: List<MangaBakaItemTitle>?,
    // KNS -->
    val genres: List<String>? = null,
    val tags: List<String>? = null,
    /** `active`, `merged` or `deleted`; a merged series points at its replacement with [mergedWith]. */
    val state: String? = null,
    @SerialName("merged_with")
    val mergedWith: Long? = null,
    @SerialName("relationships_v2")
    val relationships: List<MangaBakaRelationship>? = null,
    @SerialName("final_volume")
    private val totalVolumes: JsonElement? = null,
    // The API sends the chapter counts as strings ("29"), and as null while unknown
    @SerialName("total_chapters")
    val totalChapters: JsonElement? = null,
    @SerialName("final_chapter")
    val finalChapter: JsonElement? = null,
    // KNS <--
) {
    // KNS -->
    /** The chapter count MangaBaka lists (its total, else the final chapter), or null when it has none. */
    fun chapterCount(): Long? {
        return (totalChapters.asCount() ?: finalChapter.asCount())?.takeIf { it > 0 }
    }

    /** Only a series MangaBaka lists as completed is over: releasing, hiatus and upcoming ones keep getting chapters. */
    fun isFinished(): Boolean = status?.trim()?.lowercase() == "completed"
    // KNS <--

    fun chooseBestTitle(): String {
        // based on https://mangabaka.org/pages/announcements/15-titles-v2#finding-the-title-you-want
        // extended with zh-Latn and zh
        // KNS --> after English, the romanized and then the written title in the series' own language
        val priorities = titlePriorities()
        val bestTitlePerLanguage = priorities.associateWith { lang ->
            titles?.filter { it.language == lang }
                ?.minByOrNull {
                    when {
                        it.isPrimary -> 0
                        "official" in it.traits -> 1
                        "native" in it.traits -> 2
                        else -> 3
                    }
                }
        }

        return priorities
            // KNS <--
            .firstNotNullOfOrNull { bestTitlePerLanguage[it]?.title }
            ?: titles?.firstOrNull()?.title
            ?: "ID: $id - Could not find name! (report on the MangaBaka Discord)"
    }

    // KNS -->
    private fun titlePriorities(): List<String> {
        val original = findOriginalLanguage() ?: return TITLE_PRIORITIES
        // Covers variants such as zh-Hant, which come after the plain code
        val own = titles.orEmpty().map { it.language }.filter { it.substringBefore('-') == original }.sorted()
        val (romanized, written) = own.partition { it.endsWith("-$ROMANIZED") }
        return (listOf("en") + romanized + written + TITLE_PRIORITIES).distinct()
    }

    /**
     * The original language MangaBaka lists. A series without one goes by the title marked as native, and by its type
     * when several are, or none is.
     */
    private fun findOriginalLanguage(): String? {
        originalLanguage?.substringBefore('-')?.lowercase()?.takeIf { it.isNotBlank() }?.let { return it }
        val byType = ORIGINAL_LANGUAGES[type?.lowercase()]
        val native = titles.orEmpty().filter { "native" in it.traits }.map { it.language }
        val written = native.filterNot { it.endsWith("-$ROMANIZED") }.ifEmpty { native }.map { it.substringBefore('-') }
        return if (byType in written) byType else written.firstOrNull() ?: byType
    }
    // KNS <--

    // KNS --> the finished series' chapter count (0 while it is still releasing), from the lenient count readers above
    val finishedChapterCount: Long
        get() = if (status in COMPLETED_STATUSES) chapterCount() ?: 0 else 0

    /** The same for its volumes. */
    val finalVolume: Long
        get() = if (status in COMPLETED_STATUSES) totalVolumes.asCount() ?: 0 else 0
    // KNS <--
}

// KNS -->
private fun JsonElement?.asCount(): Long? {
    return (this as? JsonPrimitive)?.contentOrNull?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() }?.toLong()
}

@Serializable
data class MangaBakaRelationship(
    @SerialName("to_series_id")
    val seriesId: Long,
    @SerialName("relation_type")
    val relationType: String,
)
// KNS <--

@Serializable
data class MangaBakaCover(
    // KNS --> the original image, which metadata autofill prefers
    // KUN --> Search responses may omit the unscaled cover; the nullable model accepts them.
    val raw: MangaBakaRawCover? = null,
    // KUN <--
    // KNS <--
    val x250: MangaBakaScaledCover,
)

// KNS -->
@Serializable
data class MangaBakaRawCover(
    val url: String? = null,
)
// KNS <--

@Serializable
data class MangaBakaScaledCover(
    val x1: String?,
)

@Serializable
data class MangaBakaPublishData(
    @SerialName("start_date")
    val startDate: String?,
)

@Serializable
data class MangaBakaItemTitle(
    val language: String,
    val traits: List<String>,
    val title: String,
    @SerialName("is_primary")
    val isPrimary: Boolean,
)
