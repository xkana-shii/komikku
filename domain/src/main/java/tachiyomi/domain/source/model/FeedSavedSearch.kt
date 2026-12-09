package tachiyomi.domain.source.model

data class FeedSavedSearch(
    val id: Long,
    val source: Long,

    // Null for the source's latest updates
    val savedSearch: Long?,
    val global: Boolean,
    val feedOrder: Long,
)
