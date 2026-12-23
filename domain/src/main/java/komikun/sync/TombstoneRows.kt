package komikun.sync

/**
 * A raw `(source id, url)` identity a queued manga or chapter tombstone carried. The data layer
 * resolves its Hitomi legacy/canonical aliases when looking for live rows.
 */
data class TombstoneIdentity(
    val sourceId: Long,
    val url: String,
)

/**
 * Lightweight live manga projection for the tombstone sweep: only the columns the sweep compares,
 * so the sweep never maps the whole library.
 */
data class LiveMangaTombstoneRow(
    val id: Long,
    val sourceId: Long,
    val url: String,
    val lastModifiedAt: Long,
)

/** Lightweight live chapter projection for the tombstone sweep. */
data class LiveChapterTombstoneRow(
    val mangaId: Long,
    val url: String,
    val lastModifiedAt: Long,
)
