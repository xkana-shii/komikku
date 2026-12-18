// SPDX-License-Identifier: Apache-2.0
package komikun.titlefilter.ui

import exh.source.eHentaiSourceIds

/**
 * Which optional source-settings entries are shown. The title-filter section is always shown;
 * the EH settings shortcut is gated on an EH source and the hentai feature being enabled, as the
 * old entry points were.
 */
object SourcePreferencesUiPolicy {
    fun showEhSettings(sourceId: Long, isHentaiEnabled: Boolean): Boolean =
        sourceId in eHentaiSourceIds && isHentaiEnabled
}
