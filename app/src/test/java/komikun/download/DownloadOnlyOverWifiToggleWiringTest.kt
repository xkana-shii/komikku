// **Source-level wiring guard for the wifi-only download switch — not a behavioural test.**
//
// The callback lives inside a Compose `Preference.PreferenceItem.SwitchPreference`, and this module has
// no Compose harness (see `FilteredDownloadCleanupPreferenceWiringTest` and `OcrPolicySourceWiringTest`),
// so no JVM test can invoke it. The runtime wifi-only gate makes the switch re-enqueue queued work, and
// an unconditional `startDownloads()` would start the worker even with an empty queue (leaving a stray
// WorkManager request behind a preference flip). Residual gap: a green run proves the source shape,
// not that Compose invokes the callback at runtime.
package komikun.download

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import java.io.File

class DownloadOnlyOverWifiToggleWiringTest {

    private val source: String by lazy {
        File("src/main/java/eu/kanade/presentation/more/settings/screen/SettingsDownloadScreen.kt")
            .readText()
            .withoutComments()
    }

    /**
     * The defect this pins: the toggle called `startDownloads()` without checking `queueState`, so
     * flipping wifi-only with an empty queue still started the download worker.
     */
    @Test
    fun `the wifi-only switch starts downloads only while the queue is non-empty`() {
        val switch = switchPreference(source, "preference = downloadPreferences.downloadOnlyOverWifi,")
        val body = lambdaBody(switch)
        val enabled = lambdaParameter(switch)

        // The new value must be stored before the worker is started, so the worker reads it.
        val setCall = Regex(
            """downloadPreferences\s*\.\s*downloadOnlyOverWifi\s*\.\s*set\(\s*${Regex.escape(enabled)}\s*\)""",
        ).find(body)
        checkNotNull(setCall) { "the wifi-only callback does not store the new value" }

        // The start call is the body of the non-empty queue guard, with the user-picked value stored
        // ahead of it and no second, unguarded start call anywhere else in the callback.
        val guarded = Regex(
            """if\s*\(\s*downloadManager\s*\.\s*queueState\s*\.\s*value\s*\.\s*isNotEmpty\(\)\s*\)\s*\{\s*""" +
                """downloadManager\s*\.\s*startDownloads\(\)\s*\}""",
        ).find(body)
        checkNotNull(guarded) { "the wifi-only callback is missing its non-empty queue guard" }
        (setCall.range.first < guarded.range.first) shouldBe true

        val remaining = body.removeRange(guarded.range)
        remaining shouldNotContainSource """\.\s*startDownloads\s*\("""

        // And the callback still answers "write it": `false` would drop the framework's preference write.
        body.trimEnd().removeSuffix("}").trim().endsWith("true") shouldBe true
    }

    /** The balanced `Preference.PreferenceItem.SwitchPreference(…)` call binding [marker]. */
    private fun switchPreference(source: String, marker: String): String {
        val at = source.indexOf(marker)
        check(at >= 0) { "missing preference binding: $marker" }
        val open = source.lastIndexOf("SwitchPreference(", at)
        check(open >= 0) { "no SwitchPreference call for: $marker" }
        return balanced(source, open + "SwitchPreference".length)
    }

    /** The name of the `onValueChanged` lambda's parameter, from its `{ name ->` header. */
    private fun lambdaParameter(switch: String): String {
        val match = Regex("""onValueChanged\s*=\s*\{\s*(\w+)\s*->""").find(switch)
        checkNotNull(match) { "onValueChanged has no named parameter" }
        return match.groupValues[1]
    }

    /** The `{ … }` body of `onValueChanged`, brace-matched from its header. */
    private fun lambdaBody(switch: String): String {
        val at = switch.indexOf("onValueChanged")
        check(at >= 0) { "missing onValueChanged" }
        val open = switch.indexOf('{', at)
        check(open > at) { "no lambda body for onValueChanged" }
        return balanced(switch, open)
    }

    /**
     * The bracket/brace group starting at [from] (which must be the opening character), matched by
     * counting, so the guard survives reformatting.
     */
    private fun balanced(source: String, from: Int): String {
        val open = source[from]
        val close = if (open == '(') ')' else '}'
        var depth = 0
        for (i in from until source.length) {
            when (source[i]) {
                open -> depth++
                close -> {
                    depth--
                    if (depth == 0) return source.substring(from, i + 1)
                }
            }
        }
        error("unterminated $open block")
    }
}

/** Whitespace-tolerant source assertion: [pattern] must not occur in this text. */
private infix fun String.shouldNotContainSource(pattern: String) {
    if (Regex(pattern).containsMatchIn(this)) {
        fail("expected the source not to contain /$pattern/")
    }
}

/** Line and block comments removed, so no comment can stand in for the code a guard looks for. */
private fun String.withoutComments(): String = replace(Regex("""/\*[\s\S]*?\*/"""), "")
    .lines()
    .joinToString("\n") { line -> line.substringBefore("//") }
