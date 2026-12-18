// SPDX-License-Identifier: Apache-2.0
package komikun.titlefilter

/**
 * Presentation helpers for the title filter. The copy-filtered-title menu entry is only useful
 * when filtering actually produced a different, non-blank title.
 */
object TitleFilterUi {
    fun copyableFilteredTitle(rawTitle: String, filteredTitle: String): String? =
        filteredTitle.takeIf { it.isNotBlank() && it != rawTitle }
}
