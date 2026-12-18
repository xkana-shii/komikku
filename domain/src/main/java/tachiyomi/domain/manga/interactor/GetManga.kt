package tachiyomi.domain.manga.interactor

import dev.zacsweers.metro.Inject
import komikun.hitomi.HitomiIdentity
import kotlinx.coroutines.flow.Flow
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository

@Inject
class GetManga(
    private val mangaRepository: MangaRepository,
) {

    suspend fun await(id: Long): Manga? {
        return try {
            mangaRepository.getMangaById(id)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            null
        }
    }

    fun subscribe(id: Long): Flow<Manga> {
        return mangaRepository.getMangaByIdAsFlow(id)
    }

    fun subscribe(url: String, sourceId: Long): Flow<Manga?> {
        return mangaRepository.getMangaByUrlAndSourceIdAsFlow(url, sourceId)
    }

    // SY -->
    suspend fun await(url: String, sourceId: Long): Manga? {
        return mangaRepository.getMangaByUrlAndSourceId(url, sourceId)
    }
    // SY <--

    // KUN -->
    /**
     * Membership lookup for source screens: a Hitomi-family source resolves the user's favourite
     * across the whole delegated Hitomi family (preferring its own source row), falling back to the
     * exact source row even when it is not a favourite, while every other source keeps the exact
     * `(url, sourceId)` lookup. Exact [subscribe] / [await] stay exact for restore, sync and
     * workers.
     */
    fun subscribeForMembership(url: String, sourceId: Long): Flow<Manga?> {
        return if (HitomiIdentity.isHitomiFamilySourceId(sourceId)) {
            mangaRepository.getMembershipMangaByUrlAndSourceIdsAsFlow(
                url = url,
                sourceIds = HitomiIdentity.SOURCE_IDS,
                preferredSourceId = sourceId,
            )
        } else {
            mangaRepository.getMangaByUrlAndSourceIdAsFlow(url, sourceId)
        }
    }

    /** One-shot form of [subscribeForMembership]. */
    suspend fun awaitForMembership(url: String, sourceId: Long): Manga? {
        return if (HitomiIdentity.isHitomiFamilySourceId(sourceId)) {
            mangaRepository.getMembershipMangaByUrlAndSourceIds(
                url = url,
                sourceIds = HitomiIdentity.SOURCE_IDS,
                preferredSourceId = sourceId,
            )
        } else {
            mangaRepository.getMangaByUrlAndSourceId(url, sourceId)
        }
    }
    // KUN <--
}
