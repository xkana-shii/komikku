// SPDX-License-Identifier: Apache-2.0
package komikun.titlefilter

import eu.kanade.tachiyomi.ui.browse.source.SmartSearchConfig
import mihon.core.navigation.GlobalSearchRoute
import mihon.core.navigation.SmartSearchSourceRoute

/**
 * Route builders for smart search that carry the origin entry source through the whole flow. The
 * title filter uses the entry source's override wherever the entry title is searched; only a
 * missing origin source falls back to the global filter.
 */
object SmartSearchTitleFilter {
    fun globalSearchRoute(config: SmartSearchConfig?): GlobalSearchRoute = GlobalSearchRoute(
        searchQuery = config?.origTitle ?: "",
        titleDerived = config != null,
        titleFilterSourceId = config?.origSourceId,
    )

    fun sourceSearchRoute(targetSourceId: Long, config: SmartSearchConfig): SmartSearchSourceRoute =
        SmartSearchSourceRoute(
            sourceId = targetSourceId,
            origTitle = config.origTitle,
            origMangaId = config.origMangaId,
            origSourceId = config.origSourceId,
        )
}
