package mihon.core.navigation

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import java.io.File

/**
 * Guard for the Navigation 3 result bus.
 *
 * `ResultEventBus.sendResult(...)` writes into a per-key channel that only a `ResultEffect<…>` (the sole
 * consumer form in this tree) drains. A send with no consumer compiles, runs, and silently does nothing —
 * which is exactly how selection mode stopped hiding the bottom navigation: the library and updates tabs
 * posted `ShowBottomNavEvent`, and only `feedTab`'s private channel was being collected. A consumer with no
 * sender is the mirror defect: dead code that reads as a live feature.
 *
 * The check is a source scan, not a UI test: it reads every `sendResult(` call and every `ResultEffect<…>`
 * under the `app` module's main sources and compares the two sets. Matching is by event type; a
 * `resultKey` narrows it to the key expression, and a key the scan cannot read statically (for example
 * `tab.reselectEventKey`, derived per tab at the single reselect call site) is treated as dynamic, so it
 * covers any consumer of that type instead of being silently ignored.
 *
 * Limits, stated so a green run is not read as more than it is: the scan sees only this module's
 * `src/main/java` (no other module sends or consumes today) and it matches identifiers textually, not
 * through resolution.
 */
class ResultEventBusConsumersTest {

    /** One end of the bus: an event type, the key it is filed under (`null` = type default or dynamic). */
    private data class Endpoint(
        val type: String,
        val key: String?,
        val dynamicKey: Boolean,
        val where: String,
    )

    @Test
    fun `every result sent on the bus has a consumer, and every consumer a sender`() {
        val found = sources().map { (file, text) -> endpoints(text, file) }
        val sends = found.flatMap { it.first }
        val consumers = found.flatMap { it.second }

        // A broken scan must fail loudly instead of passing on empty sets.
        if (sends.size < MINIMUM_SENDS) {
            fail(
                "the scan found only ${sends.size} sendResult(…) call(s), expected at least " +
                    "$MINIMUM_SENDS: the scan is broken",
            )
        }
        if (consumers.size < MINIMUM_CONSUMERS) {
            fail(
                "the scan found only ${consumers.size} ResultEffect<…> consumer(s), expected at least " +
                    "$MINIMUM_CONSUMERS: the scan is broken",
            )
        }

        // `Unit` carries no payload, so it only means anything through its `resultKey`; every other type is
        // matched by type alone.
        val sentTypes = sends.filterNot { it.type == UNIT }.map { it.type }.toSet()
        val consumedTypes = consumers.filterNot { it.type == UNIT }.map { it.type }.toSet()

        val unconsumed = sentTypes - consumedTypes
        if (unconsumed.isNotEmpty()) {
            fail(
                "these results are sent on the Navigation 3 result bus and nothing consumes them, so the " +
                    "feature behind them is silently dead: " + sendSites(sends, unconsumed),
            )
        }

        val unsent = consumedTypes - sentTypes
        if (unsent.isNotEmpty()) {
            fail(
                "these ResultEffect<…> consumers have no sender, so they are dead code: " +
                    consumers.filter { it.type in unsent }.joinToString { "${it.type} (${it.where})" },
            )
        }

        val keyedSends = sends.filter { it.type == UNIT }
        val keyedConsumers = consumers.filter { it.type == UNIT }
        val staticSendKeys = keyedSends.filterNot { it.dynamicKey }.map { it.key }.toSet()
        val staticConsumerKeys = keyedConsumers.filterNot { it.dynamicKey }.map { it.key }.toSet()
        val hasDynamicSender = keyedSends.any { it.dynamicKey }

        val unmatchedConsumers = keyedConsumers.filter { it.dynamicKey || it.key !in staticSendKeys }
            .filterNot { hasDynamicSender }
        if (unmatchedConsumers.isNotEmpty()) {
            fail(
                "these keyed Unit consumers have no sender: " +
                    unmatchedConsumers.joinToString { "${it.key ?: "default key"} (${it.where})" },
            )
        }

        val unmatchedSends = keyedSends.filterNot { it.dynamicKey }.filter { it.key !in staticConsumerKeys }
        if (unmatchedSends.isNotEmpty()) {
            fail(
                "these keyed Unit results are sent with no consumer: " +
                    unmatchedSends.joinToString { "${it.key} (${it.where})" },
            )
        }
    }

    private fun sendSites(sends: List<Endpoint>, types: Set<String>): String =
        sends.filter { it.type in types }.joinToString { "${it.type} (${it.where})" }

    private fun sources(): List<Pair<File, String>> = ROOT.walkTopDown()
        .filter { it.isFile && it.extension == "kt" }
        .map { it to stripComments(it.readText()) }
        .toList()

    /**
     * [text] with every comment blanked out (newlines kept, so offsets and line numbers are unchanged).
     * The documentation of this very fix spells `ResultEffect<ShowBottomNavEvent>`, and a KDoc naming an
     * API must not count as a consumer of it — without this, deleting the call would still pass.
     */
    private fun stripComments(text: String): String {
        val out = StringBuilder(text)
        fun blank(from: Int, to: Int) {
            for (i in from until minOf(to, text.length)) {
                if (text[i] != '\n') out.setCharAt(i, ' ')
            }
        }
        var i = 0
        while (i < text.length) {
            when {
                text[i] == '"' -> {
                    i++
                    while (i < text.length && text[i] != '"') {
                        if (text[i] == '\\') i++
                        i++
                    }
                    i++
                }
                text.startsWith("//", i) -> {
                    val end = text.indexOf('\n', i).let { if (it < 0) text.length else it }
                    blank(i, end)
                    i = end
                }
                text.startsWith("/*", i) -> {
                    val end = text.indexOf("*/", i).let { if (it < 0) text.length else it + 2 }
                    blank(i, end)
                    i = end
                }
                else -> i++
            }
        }
        return out.toString()
    }

    /**
     * The sends and the consumers declared in one file. Both are found by their own call shape, so a file
     * that only sends (or only consumes) contributes to one side.
     */
    private fun endpoints(text: String, file: File): Pair<List<Endpoint>, List<Endpoint>> {
        val sends = mutableListOf<Endpoint>()
        val consumers = mutableListOf<Endpoint>()

        var index = text.indexOf(SEND)
        while (index >= 0) {
            val open = text.indexOf('(', index + SEND.length)
            if (open < 0) break
            val args = callArguments(text, open)
            val key = RESULT_KEY.find(args)?.groupValues?.get(1)?.trim()
            // `sendResult<TabEvent>(…)` names the event as an explicit type argument instead.
            val head = text.substring(index + SEND.length, open).trim()
            val explicit = if (head.startsWith("<") && head.endsWith(">")) {
                head.removeSurrounding("<", ">").trim()
            } else {
                null
            }
            val type = explicit?.takeIf { it.isNotEmpty() }
                ?: NAMED_RESULT.find(args)?.groupValues?.get(1)?.trim()
                ?: POSITIONAL_RESULT.find(args)?.groupValues?.get(1)?.trim()
            if (type != null) {
                sends += Endpoint(
                    type = type.substringAfterLast('.').trim(),
                    key = key?.takeIf { it.isStaticKey() },
                    dynamicKey = key != null && !key.isStaticKey(),
                    where = locate(text, index, file),
                )
            }
            index = text.indexOf(SEND, index + SEND.length)
        }

        var effect = text.indexOf(EFFECT)
        while (effect >= 0) {
            val close = text.indexOf('>', effect)
            if (close < 0) break
            val type = text.substring(effect + EFFECT.length, close).trim().substringAfterLast('.')
            val afterType = text.substring(close + 1)
            val offset = afterType.indexOfFirst { !it.isWhitespace() }
            val key = if (offset >= 0 && afterType[offset] == '(') {
                RESULT_KEY.find(callArguments(text, close + 1 + offset))?.groupValues?.get(1)?.trim()
            } else {
                null
            }
            consumers += Endpoint(
                type = type,
                key = key?.takeIf { it.isStaticKey() },
                dynamicKey = key != null && !key.isStaticKey(),
                where = locate(text, effect, file),
            )
            effect = text.indexOf(EFFECT, close)
        }

        return sends to consumers
    }

    /** The text between the parentheses that open at [open], skipping nested calls and string literals. */
    private fun callArguments(text: String, open: Int): String {
        if (text.getOrNull(open) != '(') return ""
        var depth = 0
        var i = open
        while (i < text.length) {
            when (text[i]) {
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth == 0) return text.substring(open + 1, i)
                }
                '"' -> {
                    i++
                    while (i < text.length && text[i] != '"') {
                        if (text[i] == '\\') i++
                        i++
                    }
                }
                '/' -> if (text.getOrNull(i + 1) == '/') {
                    i = text.indexOf('\n', i).let { if (it < 0) text.length else it }
                }
            }
            i++
        }
        return text.substring(open + 1)
    }

    /** `file:line` of [offset], so a failure names the call site. */
    private fun locate(text: String, offset: Int, file: File): String =
        file.path.substringAfterLast('/') + ":" + (text.take(offset).count { it == '\n' } + 1)

    /** A `resultKey` the scan can compare textually, e.g. `TopLevelRoute.Library.reselectEventKey`. */
    private fun String.isStaticKey(): Boolean = STATIC_KEY.matches(this)

    private companion object {
        /**
         * The app module is the unit-test working directory (see `NavigationRouteRegistryTest`), so a
         * relative path reaches this module's main sources without depending on the checkout location.
         */
        val ROOT = File("src/main/java")

        const val SEND = "sendResult"
        const val EFFECT = "ResultEffect<"
        const val UNIT = "Unit"

        /** Floors that make a scan which stopped matching fail instead of passing on nothing. */
        const val MINIMUM_SENDS = 9
        const val MINIMUM_CONSUMERS = 10

        val RESULT_KEY = Regex("""\bresultKey\s*=\s*([^,\n)]+)""")
        val NAMED_RESULT = Regex("""\bresult\s*=\s*([A-Za-z_][\w.]*)""")

        /** A positional argument: a type name (capitalised) followed by `(`, `)`, `,` or the end. */
        val POSITIONAL_RESULT = Regex("""^\s*([A-Z][\w.]*)\s*(?:[(,)]|$)""")

        /** A qualified constant/expression: something like `TopLevelRoute.Library.reselectEventKey`. */
        val STATIC_KEY = Regex("""[A-Z]\w*(?:\.\w+)+""")
    }
}
