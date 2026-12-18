package komikun.titlefilter

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TitleFilterEngineTest {

    private val bothBrackets = TitleFilterConfig(
        stripLeadingBrackets = true,
        stripTrailingBrackets = true,
    )

    private val bracketPairs = listOf(
        '(' to ')',
        '[' to ']',
        '{' to '}',
        '<' to '>',
        '（' to '）',
        '［' to '］',
        '｛' to '｝',
        '【' to '】',
        '〈' to '〉',
        '《' to '》',
        '〔' to '〕',
        '「' to '」',
        '『' to '』',
    )

    @Test
    fun `every supported bracket pair is stripped at the start`() {
        bracketPairs.forEach { (open, close) ->
            assertEquals(
                "Title",
                TitleFilterEngine.filter("$open group $close Title", bothBrackets),
                "leading $open$close",
            )
        }
    }

    @Test
    fun `every supported bracket pair is stripped at the end`() {
        bracketPairs.forEach { (open, close) ->
            assertEquals(
                "Title",
                TitleFilterEngine.filter("Title $open group $close", bothBrackets),
                "trailing $open$close",
            )
        }
    }

    @Test
    fun `nested bracket groups are stripped with their contents`() {
        assertEquals("Title", TitleFilterEngine.filter("((a) [b]) Title", bothBrackets))
        assertEquals("Title", TitleFilterEngine.filter("Title ((a) [b])", bothBrackets))
        assertEquals("Title", TitleFilterEngine.filter("([a] {b}) Title", bothBrackets))
    }

    @Test
    fun `fullwidth and cjk bracket pairs strip nested segments`() {
        assertEquals("作品", TitleFilterEngine.filter("【著者（改）】作品", bothBrackets))
        assertEquals("作品", TitleFilterEngine.filter("作品『第1巻』", bothBrackets))
        assertEquals("《作品》", TitleFilterEngine.filter("《作品》", TitleFilterConfig(stripLeadingBrackets = true)))
    }

    @Test
    fun `the documented example title is reduced to Astroboy`() {
        val title = "[free bookz] Astroboy [Aozora Books] [colored] (2023) {free here}"

        assertEquals("Astroboy", TitleFilterEngine.filter(title, bothBrackets))
    }

    @Test
    fun `leading and trailing options are independent`() {
        val title = "[a] Title [b]"

        assertEquals("Title [b]", TitleFilterEngine.filter(title, TitleFilterConfig(stripLeadingBrackets = true)))
        assertEquals("[a] Title", TitleFilterEngine.filter(title, TitleFilterConfig(stripTrailingBrackets = true)))
        assertEquals("Title", TitleFilterEngine.filter(title, bothBrackets))
        assertEquals(title, TitleFilterEngine.filter(title, TitleFilterConfig()))
    }

    @Test
    fun `mid-title brackets are preserved`() {
        val title = "Title [extra] more"

        assertEquals(title, TitleFilterEngine.filter(title, bothBrackets))
        assertEquals(
            "Title [group] (2023)",
            TitleFilterEngine.filter("Title [group] (2023)", TitleFilterConfig(stripLeadingBrackets = true)),
        )
        assertEquals(
            "[group] Title",
            TitleFilterEngine.filter("[group] Title", TitleFilterConfig(stripTrailingBrackets = true)),
        )
    }

    @Test
    fun `unmatched brackets do not strip or crash`() {
        val leadingOnly = TitleFilterConfig(stripLeadingBrackets = true)
        val trailingOnly = TitleFilterConfig(stripTrailingBrackets = true)

        assertEquals("[unclosed Title", TitleFilterEngine.filter("[unclosed Title", leadingOnly))
        assertEquals("unmatched] Title", TitleFilterEngine.filter("unmatched] Title", leadingOnly))
        assertEquals("(a] Title", TitleFilterEngine.filter("(a] Title", leadingOnly))
        assertEquals("Title [unclosed", TitleFilterEngine.filter("Title [unclosed", trailingOnly))
        assertEquals("Title unmatched]", TitleFilterEngine.filter("Title unmatched]", trailingOnly))
        assertEquals("Title (a]", TitleFilterEngine.filter("Title (a]", trailingOnly))
        assertEquals("Title [unclosed", TitleFilterEngine.filter("Title [unclosed", bothBrackets))
    }

    @Test
    fun `repeated segments are stripped until stable`() {
        val title = "[a] [b]   (c) Title [d] {e} [f]"

        val filtered = TitleFilterEngine.filter(title, bothBrackets)
        assertEquals("Title", filtered)
        assertEquals(filtered, TitleFilterEngine.filter(filtered, bothBrackets))

        val nested = "((a) [b]) Mixed [mid] Title ((c) [d])"
        val nestedFiltered = TitleFilterEngine.filter(nested, bothBrackets)
        assertEquals("Mixed [mid] Title", nestedFiltered)
        assertEquals(nestedFiltered, TitleFilterEngine.filter(nestedFiltered, bothBrackets))
    }

    @Test
    fun `a very long run of leading and trailing segments is reduced`() {
        val leading = "[a] ".repeat(200) + "Title"
        val trailing = "Title " + "[b] ".repeat(200).trimEnd()

        assertEquals("Title", TitleFilterEngine.filter(leading, TitleFilterConfig(stripLeadingBrackets = true)))
        assertEquals("Title", TitleFilterEngine.filter(trailing, TitleFilterConfig(stripTrailingBrackets = true)))
    }

    @Test
    fun `deeply nested brackets are processed without recursion`() {
        val depth = 200
        val nestedGroup = "(".repeat(depth) + "group" + ")".repeat(depth)

        assertEquals(
            "Title",
            TitleFilterEngine.filter("$nestedGroup Title", TitleFilterConfig(stripLeadingBrackets = true)),
        )
    }

    @Test
    fun `prefix and suffix patterns are literal`() {
        val prefix = TitleFilterConfig(
            patterns = listOf(
                TitleFilterPattern(TitleFilterPatternType.PREFIX, "[x]"),
                TitleFilterPattern(TitleFilterPatternType.PREFIX, "pre"),
            ),
        )
        val suffix = TitleFilterConfig(
            patterns = listOf(
                TitleFilterPattern(TitleFilterPatternType.SUFFIX, "(.*)"),
                TitleFilterPattern(TitleFilterPatternType.SUFFIX, "suf"),
            ),
        )

        assertEquals("Title", TitleFilterEngine.filter("[x] pre pre Title", prefix))
        assertEquals("Title", TitleFilterEngine.filter("Title suf suf (.*)", suffix))
        assertEquals("Title", TitleFilterEngine.filter("Title", prefix))
        assertEquals("Title", TitleFilterEngine.filter("Title", suffix))
    }

    @Test
    fun `regex patterns remove matches on the full title`() {
        val bracketed = TitleFilterConfig(
            patterns = listOf(TitleFilterPattern(TitleFilterPatternType.REGEX, "\\[.*?]")),
        )
        val year = TitleFilterConfig(
            patterns = listOf(TitleFilterPattern(TitleFilterPatternType.REGEX, "\\s*\\(\\d{4}\\)")),
        )

        assertEquals("Title", TitleFilterEngine.filter("Title [a] [b]", bracketed))
        assertEquals("Title", TitleFilterEngine.filter("Title (2023)", year))
        assertEquals(
            "Extra",
            TitleFilterEngine.filter(
                "Title Extra",
                TitleFilterConfig(
                    patterns = listOf(TitleFilterPattern(TitleFilterPatternType.REGEX, "(?i)title")),
                ),
            ),
        )
    }

    @Test
    fun `invalid regex is ignored and reported as invalid`() {
        val invalid = TitleFilterPattern(TitleFilterPatternType.REGEX, "[")
        val config = TitleFilterConfig(patterns = listOf(invalid))

        assertEquals("Title", TitleFilterEngine.filter("Title", config))
        assertFalse(TitleFilterEngine.isValidPattern(invalid))
        assertTrue(TitleFilterEngine.isValidPattern(TitleFilterPattern(TitleFilterPatternType.REGEX, "\\d+")))
        assertTrue(TitleFilterEngine.isValidPattern(TitleFilterPattern(TitleFilterPatternType.PREFIX, "[")))
    }

    @Test
    fun `zero-length regex matches do not hang or change the title`() {
        val zeroOrMore = TitleFilterConfig(
            patterns = listOf(TitleFilterPattern(TitleFilterPatternType.REGEX, "a*")),
        )
        val empty = TitleFilterConfig(
            patterns = listOf(TitleFilterPattern(TitleFilterPatternType.REGEX, "")),
        )

        assertEquals("Title", TitleFilterEngine.filter("Title", zeroOrMore))
        assertEquals("Title", TitleFilterEngine.filter("Title", empty))
        // A matching title removes every `a` once and then stabilises instead of hanging.
        assertEquals("bnn", TitleFilterEngine.filter("banana", zeroOrMore))
    }

    @Test
    fun `empty results fall back to the trimmed original`() {
        assertEquals("[Only Brackets]", TitleFilterEngine.filter("[Only Brackets]", bothBrackets))
        assertEquals(
            "[Only Brackets]",
            TitleFilterEngine.filter("  [Only Brackets]  ", bothBrackets),
        )
        val everything = TitleFilterConfig(
            patterns = listOf(TitleFilterPattern(TitleFilterPatternType.REGEX, ".*")),
        )
        assertEquals("Title", TitleFilterEngine.filter("Title", everything))
    }

    @Test
    fun `blank input stays blank`() {
        assertEquals("", TitleFilterEngine.filter("", bothBrackets))
        assertEquals("   ", TitleFilterEngine.filter("   ", bothBrackets))
    }

    @Test
    fun `pattern order is preserved`() {
        val first = TitleFilterConfig(
            patterns = listOf(
                TitleFilterPattern(TitleFilterPatternType.PREFIX, "A"),
                TitleFilterPattern(TitleFilterPatternType.PREFIX, "B"),
            ),
        )
        val reversed = TitleFilterConfig(
            patterns = listOf(
                TitleFilterPattern(TitleFilterPatternType.PREFIX, "B"),
                TitleFilterPattern(TitleFilterPatternType.PREFIX, "A"),
            ),
        )

        assertEquals("Title", TitleFilterEngine.filter("A B Title", first))
        assertEquals("B Title", TitleFilterEngine.filter("A B Title", reversed))
    }

    @Test
    fun `brackets are stripped before custom patterns run`() {
        val config = TitleFilterConfig(
            stripLeadingBrackets = true,
            patterns = listOf(
                TitleFilterPattern(TitleFilterPatternType.PREFIX, "prefix"),
                TitleFilterPattern(TitleFilterPatternType.SUFFIX, "suffix"),
            ),
        )

        assertEquals("Title", TitleFilterEngine.filter("[group] prefix Title suffix", config))
    }
}
