package tachiyomi.domain.manga.model

/**
 * KUN -->
 * A non-library manga row a "clear database" run deleted: its server key and the row's own
 * `lastModifiedAt` (Unix seconds), so the tombstone can be queued with the time it is as new as.
 * Ported from TachiyomiSY (jobobby04/TachiyomiSY#1716).
 */
data class RemovedManga(
    val sourceId: Long,
    val url: String,
    val lastModifiedAt: Long,
)
