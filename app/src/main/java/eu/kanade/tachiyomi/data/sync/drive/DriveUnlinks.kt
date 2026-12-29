// KNS -->
package eu.kanade.tachiyomi.data.sync.drive

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.sync.mangaTombstoneKey
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.sync.TrackerUnlinkRecorder

internal const val TRACKER_KEY_SEPARATOR = '\u001f'

@Inject
@ContributesBinding(AppScope::class)
class SyncTrackerUnlinkRecorder(
    private val syncPreferences: SyncPreferences,
    private val mangaRepository: MangaRepository,
) : TrackerUnlinkRecorder {
    override suspend fun rememberUnlinked(mangaId: Long, trackerId: Long) {
        if (!syncPreferences.syncsWithGoogleDrive()) return
        val manga = mangaRepository.getMangaByIds(listOf(mangaId)).firstOrNull() ?: return
        syncPreferences.rememberUnlinkedTracker(
            "${mangaTombstoneKey(manga.source, manga.url)}$TRACKER_KEY_SEPARATOR$trackerId",
        )
    }
}
// KNS <--
