// KNS -->
package mihon.core.migration.migrations

import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import mihon.core.migration.MigrationContext
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

/**
 * The fork's own reader automation is replaced by Mihon's auto scroll. Anyone who had it switched on gets
 * the new controls and their speed, and the retired keys disappear.
 */
class MoveAutoScrollSettingsMigrationTest {

    private fun <T> pref(set: Boolean, value: T) = mockk<Preference<T>>(relaxed = true) {
        every { isSet() } returns set
        every { get() } returns value
    }

    @Test
    fun `an enabled fork auto scroll turns on the controls and keeps its speed`() = runBlocking {
        val scroll = pref(true, true)
        val speed = pref(true, 12)
        val flip = pref(false, false)
        val flipInterval = pref(false, -1)
        val oldSyInterval = pref(false, -1f)
        val maxChapters = pref(true, 5)
        val maxMinutes = pref(true, 15)
        val autoScroll = pref(false, false)
        val interval = pref(false, 8)
        val store = mockk<PreferenceStore> {
            every { getFloat("eh_util_autoscroll_interval", -1f) } returns oldSyInterval
            every { getBoolean("pref_auto_scroll", false) } returns scroll
            every { getBoolean("pref_auto_flip", false) } returns flip
            every { getInt("pref_auto_scroll_speed", -1) } returns speed
            every { getInt("pref_auto_flip_interval", -1) } returns flipInterval
            every { getInt("pref_automation_max_chapters", 0) } returns maxChapters
            every { getInt("pref_automation_max_minutes", 0) } returns maxMinutes
        }
        val readerPreferences = mockk<ReaderPreferences>(relaxed = true) {
            every { this@mockk.autoScroll } returns autoScroll
            every { autoScrollInterval } returns interval
            every { smoothAutoScroll } returns pref(false, true)
            every { autoscrollGesturesEnabled } returns pref(false, false)
            every { autoscrollGestureToastsEnabled } returns pref(false, true)
        }

        val completed = MoveAutoScrollSettingsMigration(store, readerPreferences).invoke(MigrationContext(false, 0))

        assertTrue(completed)
        verify { autoScroll.set(true) }
        verify { interval.set(12) }
        verify { scroll.delete() }
        verify { speed.delete() }
        verify { maxChapters.delete() }
        verify { maxMinutes.delete() }
    }
}
// KNS <--
