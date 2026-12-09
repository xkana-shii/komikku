package eu.kanade.domain.sync

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.data.sync.PendingMangaDeletion
import eu.kanade.tachiyomi.data.sync.mangaTombstoneKey
import tachiyomi.domain.sync.MangaTombstoneRecorder

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class SyncMangaTombstoneRecorder(
    private val syncPreferences: SyncPreferences,
) : MangaTombstoneRecorder {
    // KUN -->
    // The row's own `lastModifiedAt` rides along, so a peer can tell this deletion from a copy it
    // modified afterwards (see `applyDeletions`).
    override fun rememberDeletedManga(sourceId: Long, mangaUrl: String, lastModifiedAt: Long) {
        syncPreferences.rememberDeletedManga(
            listOf(PendingMangaDeletion(mangaTombstoneKey(sourceId, mangaUrl), lastModifiedAt)),
        )
    }
    // KUN <--
}
