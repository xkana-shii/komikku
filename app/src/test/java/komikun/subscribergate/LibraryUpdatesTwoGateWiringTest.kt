package komikun.subscribergate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import java.io.File

/**
 * Pins the Library and Updates two-gate lifecycle wiring: one shared [SubscriberGate] per ViewModel,
 * an inner `stateIn` with a 0s shared gate (stops upstream immediately when the outer state lets go)
 * and an outer `stateIn` with a 5s shared gate (instant tab return grace period). A regression to
 * `Eagerly`, a separate gate, or the wrong timeout must fail this guard.
 */
class LibraryUpdatesTwoGateWiringTest {

    @Test
    fun `library and updates share one 0s inner and 5s outer subscriber gate`() {
        assertTwoGateWiring(
            source = File("src/main/java/eu/kanade/tachiyomi/ui/library/LibraryViewModel.kt").readText(),
            inner = "library",
            outer = "state",
        )
        assertTwoGateWiring(
            source = File("src/main/java/eu/kanade/tachiyomi/ui/updates/UpdatesViewModel.kt").readText(),
            inner = "updateItems",
            outer = "state",
        )
    }

    private fun assertTwoGateWiring(source: String, inner: String, outer: String) {
        Regex("""SubscriberGate\(\)""").findAll(source).count() shouldBe 1
        val allStateIn = Regex("""\.stateIn\(""").findAll(source).count()
        val gatedStateIn = Regex(
            """\.stateIn\(\s*viewModelScope \+ subscriberGate,\s*""" +
                """subscriberGate\.whileSubscribed\((0\.seconds|5\.seconds)\),\s*(null|State\(\))\s*\)""",
        ).findAll(source).toList()
        allStateIn shouldBe 2
        gatedStateIn.size shouldBe 2
        gatedStateIn.count { it.groupValues[1] == "0.seconds" && it.groupValues[2] == "null" } shouldBe 1
        gatedStateIn.count { it.groupValues[1] == "5.seconds" && it.groupValues[2] == "State()" } shouldBe 1

        val innerStart = source.indexOf("private val $inner =")
        val outerStart = source.indexOf("val $outer: StateFlow<State> =")
        check(innerStart >= 0) { "missing inner flow: $inner" }
        check(outerStart > innerStart) { "missing outer state: $outer" }
        val innerSection = source.substring(innerStart, outerStart)
        val outerSection = source.substring(outerStart)
        if (!Regex(
                """\.stateIn\(\s*viewModelScope \+ subscriberGate,\s*""" +
                    """subscriberGate\.whileSubscribed\(0\.seconds\),\s*null\s*\)""",
            ).containsMatchIn(innerSection)
        ) {
            fail("$inner must use the shared 0s gate")
        }
        if (!Regex(
                """\.stateIn\(\s*viewModelScope \+ subscriberGate,\s*""" +
                    """subscriberGate\.whileSubscribed\(5\.seconds\),\s*State\(\)\s*\)""",
            ).containsMatchIn(outerSection)
        ) {
            fail("$outer must use the shared 5s gate")
        }
    }
}
