// SPDX-License-Identifier: Apache-2.0
package komikun.titlefilter.ui

import komikun.titlefilter.TitleFilterConfig

/**
 * The visible state of the per-source title-filter section: an enabled override shows the
 * source's own leading/trailing/pattern controls, while a disabled override shows only the
 * global-fallback notice.
 */
data class TitleFilterSourceSectionState(
    val overrideEnabled: Boolean,
    val config: TitleFilterConfig = TitleFilterConfig(),
) {
    val showOverrideControls: Boolean = overrideEnabled
    val showGlobalFallback: Boolean = !overrideEnabled
    val leadingBracketsChecked: Boolean = overrideEnabled && config.stripLeadingBrackets
    val trailingBracketsChecked: Boolean = overrideEnabled && config.stripTrailingBrackets
    val patternCount: Int = config.patterns.size
}
