// KNS -->
package komikun.sync

import eu.kanade.tachiyomi.data.sync.isStageUpdateDue
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class SyncStageUpdateTest {

    @Test
    fun `chunks of a download of unknown size are not each posted`() {
        isStageUpdateDue(shownDone = 0, done = 0, total = 0, sinceShownMillis = 5_000) shouldBe false
        isStageUpdateDue(shownDone = 3, done = 4, total = 0, sinceShownMillis = 100) shouldBe false
        isStageUpdateDue(shownDone = 3, done = 4, total = 0, sinceShownMillis = 500) shouldBe true
    }

    @Test
    fun `the last item is posted at once, but only once`() {
        isStageUpdateDue(shownDone = 99, done = 100, total = 100, sinceShownMillis = 1) shouldBe true
        isStageUpdateDue(shownDone = 100, done = 100, total = 100, sinceShownMillis = 5_000) shouldBe false
    }
}
// KNS <--
