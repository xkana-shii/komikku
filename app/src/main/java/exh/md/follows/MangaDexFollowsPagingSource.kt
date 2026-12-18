package exh.md.follows

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.online.all.MangaDex
import exh.source.getMainSource
import tachiyomi.data.source.BaseSourcePagingSource
import tachiyomi.domain.source.model.SourceNotInstalledException
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * LatestUpdatesPager inherited from the general Pager.
 */
class MangaDexFollowsPagingSource(
    // KMK -->
    source: Source,
    // KMK <--
) : BaseSourcePagingSource({ source }, Injekt.get()) {

    override suspend fun requestNextPage(source: Source, currentPage: Int): MangasPage {
        // KMK -->
        // Komikku's MangaDex, or a failed page: a restored screen gets a stub when the sources haven't loaded yet,
        // and the extension's own source when building Komikku's failed. Casting it crashed the app.
        val mangadex = source.getMainSource<MangaDex>() ?: throw SourceNotInstalledException()
        // KMK <--
        return mangadex.fetchFollows(currentPage)
    }
}
