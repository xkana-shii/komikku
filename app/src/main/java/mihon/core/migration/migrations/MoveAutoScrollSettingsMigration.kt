package mihon.core.migration.migrations

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mihon.core.migration.Migration
import mihon.core.migration.MigrationContext
import tachiyomi.core.common.preference.PreferenceStore
import kotlin.math.roundToInt

/**
 * Moves SY's auto scroll interval to Mihon's auto scroll, and shows its controls to anyone who set up SY's.
 *
 * KNS: also carries the fork's own reader automation over (`pref_auto_scroll`, `pref_auto_scroll_speed`,
 * `pref_auto_flip`, `pref_auto_flip_interval`, and the retired stop limits), which Mihon's auto scroll replaces.
 */
@Inject
@ContributesIntoSet(AppScope::class)
class MoveAutoScrollSettingsMigration(
    private val preferenceStore: PreferenceStore,
    private val readerPreferences: ReaderPreferences,
) : Migration {
    override val version: Float = 90f

    override suspend fun invoke(migrationContext: MigrationContext): Boolean = withContext(Dispatchers.IO) {
        val oldInterval = preferenceStore.getFloat("eh_util_autoscroll_interval", -1f)
        // -1 is what SY stored for an empty or invalid interval, which turned auto scroll off
        val intervalSet = oldInterval.isSet() && oldInterval.get() != -1f
        val usedAutoScroll = intervalSet ||
            readerPreferences.smoothAutoScroll.isSet() ||
            readerPreferences.autoscrollGesturesEnabled.isSet() ||
            readerPreferences.autoscrollGestureToastsEnabled.isSet()

        if (usedAutoScroll) readerPreferences.autoScroll.set(true)
        if (intervalSet) {
            val interval = oldInterval.get().roundToInt().coerceIn(ReaderPreferences.AUTO_SCROLL_INTERVALS)
            readerPreferences.autoScrollInterval.set(interval)
        }
        if (oldInterval.isSet()) oldInterval.delete()

        // KNS -->
        val knsScroll = preferenceStore.getBoolean("pref_auto_scroll", false)
        val knsFlip = preferenceStore.getBoolean("pref_auto_flip", false)
        val knsScrollSpeed = preferenceStore.getInt("pref_auto_scroll_speed", -1)
        val knsFlipInterval = preferenceStore.getInt("pref_auto_flip_interval", -1)
        if (knsScroll.get() || knsFlip.get()) readerPreferences.autoScroll.set(true)
        // Seconds per screen, or between flips, are both Mihon's interval; a scroll speed set by hand wins
        val knsInterval = when {
            knsScroll.get() && knsScrollSpeed.get() > 0 -> knsScrollSpeed.get()
            knsFlip.get() && knsFlipInterval.get() > 0 -> knsFlipInterval.get()
            else -> null
        }
        if (knsInterval != null && !intervalSet) {
            readerPreferences.autoScrollInterval.set(knsInterval.coerceIn(ReaderPreferences.AUTO_SCROLL_INTERVALS))
        }
        listOf(
            knsScroll,
            knsFlip,
            knsScrollSpeed,
            knsFlipInterval,
            preferenceStore.getInt("pref_automation_max_chapters", 0),
            preferenceStore.getInt("pref_automation_max_minutes", 0),
        ).forEach { if (it.isSet()) it.delete() }
        // KNS <--

        return@withContext true
    }
}
