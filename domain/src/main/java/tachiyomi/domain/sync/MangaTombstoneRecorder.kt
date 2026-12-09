package tachiyomi.domain.sync

/** Records a locally hard-deleted manga for the next SyncYomi v2 deletion upload. */
fun interface MangaTombstoneRecorder {
    // KUN -->
    /**
     * @param lastModifiedAt the deleted row's own `lastModifiedAt` (Unix seconds): the tombstone is
     * only as new as the row, so a copy a peer modified afterwards survives it.
     */
    fun rememberDeletedManga(sourceId: Long, mangaUrl: String, lastModifiedAt: Long)
    // KUN <--
}
