// KNS -->
package eu.kanade.tachiyomi.data.sync

import eu.kanade.tachiyomi.BuildConfig
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class PreSyncBackupTest {
    private fun name(date: String) = "${BuildConfig.APPLICATION_ID}_presync_$date.tachibk"

    @Test
    fun `the last ten are kept and the newest of each recent day`() {
        val today = (10..25).map { name("2026-12-28_$it-00-00") }
        val before = (15..27).flatMap { listOf(name("2026-12-${it}_08-00-00"), name("2026-12-${it}_20-00-00")) }
        preSyncBackupsToKeep(today + before) shouldContainExactlyInAnyOrder
            today.takeLast(10) + (22..27).map { name("2026-12-${it}_20-00-00") }
    }

    @Test
    fun `other backups are never picked for deletion`() {
        isPreSyncBackup("${BuildConfig.APPLICATION_ID}_2026-12-28_10-00-00.tachibk") shouldBe false
        isPreSyncBackup(name("2026-12-28_10-00-00")) shouldBe true
    }
}
// KNS <--
