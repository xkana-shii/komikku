package tachiyomi.core.common.preference

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.time.Duration.Companion.seconds

// KNS -->
class DeferredPreferenceTest {

    private class Counting(private val delegate: Preference<Int>) : Preference<Int> by delegate {
        var writes = 0
        override fun set(value: Int) {
            writes++
            delegate.set(value)
        }
    }

    private val stored = Counting(InMemoryPreferenceStore().getInt("count", 0))
    private val preference = DeferredPreference(stored)

    @Test
    fun `a write goes straight through outside of a deferral`() {
        preference.set(3)

        stored.get() shouldBe 3
        stored.writes shouldBe 1
    }

    @Test
    fun `many writes are saved once per interval and at the end`() = runTest {
        deferPreferenceWrites(preference, interval = 30.seconds) {
            repeat(100) {
                preference.set(preference.get() + 1)
                delay(1.seconds)
            }
            preference.get() shouldBe 100
        }

        stored.get() shouldBe 100
        stored.writes shouldBe 4
    }

    @Test
    fun `a write is visible at once but not stored yet`() = runTest {
        deferPreferenceWrites(preference) {
            preference.set(5)
            preference.get() shouldBe 5
            preference.changes().first() shouldBe 5
            stored.get() shouldBe 0
        }
    }

    @Test
    fun `a failing block still saves`() = runTest {
        assertThrows<IllegalStateException> {
            deferPreferenceWrites(preference) {
                preference.set(7)
                error("failed")
            }
        }

        stored.get() shouldBe 7
        preference.isDeferring shouldBe false
    }

    @Test
    fun `a cancelled block still saves`() = runTest {
        val job = launch {
            deferPreferenceWrites(preference) {
                preference.set(9)
                awaitCancellation()
            }
        }
        runCurrent()
        job.cancel()
        job.join()

        stored.get() shouldBe 9
        preference.isDeferring shouldBe false
    }

    @Test
    fun `nothing is written when nothing changed`() = runTest {
        deferPreferenceWrites(preference) { delay(120.seconds) }

        stored.writes shouldBe 0
    }
}
// KNS <--
