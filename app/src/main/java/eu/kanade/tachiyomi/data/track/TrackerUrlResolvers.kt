package eu.kanade.tachiyomi.data.track

import eu.kanade.presentation.manga.components.TrackerLink
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.track.hikka.HikkaApi
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaTracker
import tachiyomi.domain.manga.service.TrackerUrlResolver

// KNS -->
/**
 * Resolves the tracker ids an entry carries ([Manga.trackers]) to links on the tracker's own site.
 *
 * Mihon registers one resolver per tracker through Metro multibindings; this fork keeps its
 * [TrackerManager], so the same table is built here from it. Trackers are only used for their
 * name and logo, so a tracker the user is logged out of still links.
 */
class TrackerUrlResolvers(trackerManager: TrackerManager) {

    private val resolvers: Map<MangaTracker, TrackerUrlResolver> = buildMap {
        fun tracker(mangaTracker: MangaTracker, tracker: Tracker, url: (String) -> String?) {
            put(
                mangaTracker,
                object : TrackerUrlResolver {
                    override val mangaTracker = mangaTracker
                    override val name = tracker.name
                    override fun getLogo() = tracker.getLogo()
                    override fun url(remoteId: String) = url(remoteId)
                },
            )
        }

        fun site(mangaTracker: MangaTracker, name: String, logo: Int, url: (String) -> String?) {
            put(
                mangaTracker,
                object : TrackerUrlResolver {
                    override val mangaTracker = mangaTracker
                    override val name = name
                    override fun getLogo() = logo
                    override fun url(remoteId: String) = url(remoteId)
                },
            )
        }

        tracker(MangaTracker.AniList, trackerManager.aniList) { "https://anilist.co/manga/$it" }
        tracker(MangaTracker.Bangumi, trackerManager.bangumi) { "https://bangumi.tv/subject/$it" }
        // Comick ids are slugs without a stable public page
        tracker(MangaTracker.Comick, trackerManager.comick) { null }
        tracker(MangaTracker.Hikka, trackerManager.hikka) { "${HikkaApi.BASE_URL}/manga/$it" }
        tracker(MangaTracker.Kitsu, trackerManager.kitsu) { "https://kitsu.app/manga/$it" }
        tracker(MangaTracker.MangaBaka, trackerManager.mangaBaka) { "https://mangabaka.org/$it" }
        tracker(MangaTracker.MangaUpdates, trackerManager.mangaUpdates) {
            val pageId = it.toLongOrNull()?.toString(36) ?: it
            "https://www.mangaupdates.com/series/$pageId"
        }
        tracker(MangaTracker.MyAnimeList, trackerManager.myAnimeList) { "https://myanimelist.net/manga/$it" }
        tracker(MangaTracker.Shikimori, trackerManager.shikimori) { "https://shikimori.io/mangas/$it" }
        site(MangaTracker.AnimePlanet, "Anime-Planet", R.drawable.brand_animeplanet) {
            "https://www.anime-planet.com/manga/$it"
        }
        site(MangaTracker.NovelUpdates, "Novel Updates", R.drawable.brand_novelupdates) {
            "https://www.novelupdates.com/series/$it/"
        }
    }

    fun linksFor(manga: Manga): List<TrackerLink> = manga.trackers.mapNotNull { (tracker, remoteId) ->
        resolvers[tracker]?.let { resolver ->
            TrackerLink(
                name = resolver.name,
                logo = resolver.getLogo(),
                remoteId = remoteId,
                url = resolver.url(remoteId),
            )
        }
    }
}
// KNS <--
