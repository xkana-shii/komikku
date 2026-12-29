// KNS -->
package tachiyomi.domain.sync

/** Records a tracker the user unlinked from an entry, so a sync unlinks it on the other devices too. */
fun interface TrackerUnlinkRecorder {
    suspend fun rememberUnlinked(mangaId: Long, trackerId: Long)
}
// KNS <--
