package komikun.titlefilter

object TitleFilterEngine {

    private const val MAX_PATTERN_PASSES = 1_000

    private val OPEN_TO_CLOSE: Map<Char, Char> = mapOf(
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

    private val CLOSE_TO_OPEN: Map<Char, Char> = OPEN_TO_CLOSE.entries.associate { (open, close) -> close to open }

    fun filter(title: String, config: TitleFilterConfig): String {
        if (title.isBlank()) return title

        var result = title
        if (config.stripLeadingBrackets) {
            result = stripLeadingBrackets(result)
        }
        if (config.stripTrailingBrackets) {
            result = stripTrailingBrackets(result)
        }
        config.patterns.forEach { pattern ->
            result = applyPattern(result, pattern)
        }

        result = result.trim()
        if (result.isBlank()) return title.trim()
        return result
    }

    fun isValidPattern(pattern: TitleFilterPattern): Boolean = when (pattern.type) {
        TitleFilterPatternType.REGEX -> isValidRegex(pattern.pattern)
        TitleFilterPatternType.PREFIX, TitleFilterPatternType.SUFFIX -> true
    }

    fun isValidRegex(pattern: String): Boolean = try {
        Regex(pattern)
        true
    } catch (_: Exception) {
        false
    }

    private fun stripLeadingBrackets(input: String): String {
        var current = input
        while (true) {
            val start = current.indexOfFirst { !it.isWhitespace() }
            if (start < 0) return current
            val end = matchingCloseIndex(current, start) ?: return current
            current = current.substring(end + 1).trimStart()
        }
    }

    private fun stripTrailingBrackets(input: String): String {
        var current = input
        while (true) {
            val end = current.indexOfLast { !it.isWhitespace() }
            if (end < 0) return current
            val start = matchingOpenIndex(current, end) ?: return current
            current = current.substring(0, start).trimEnd()
        }
    }

    private fun matchingCloseIndex(text: String, start: Int): Int? {
        val firstClose = OPEN_TO_CLOSE[text[start]] ?: return null
        val stack = ArrayDeque<Char>()
        stack.addLast(firstClose)

        for (i in start + 1 until text.length) {
            val c = text[i]
            val close = OPEN_TO_CLOSE[c]
            if (close != null) {
                stack.addLast(close)
                continue
            }
            if (c in CLOSE_TO_OPEN) {
                if (stack.lastOrNull() != c) return null
                stack.removeLast()
                if (stack.isEmpty()) return i
            }
        }
        return null
    }

    private fun matchingOpenIndex(text: String, end: Int): Int? {
        val firstOpen = CLOSE_TO_OPEN[text[end]] ?: return null
        val stack = ArrayDeque<Char>()
        stack.addLast(firstOpen)

        for (i in end - 1 downTo 0) {
            val c = text[i]
            val open = CLOSE_TO_OPEN[c]
            if (open != null) {
                stack.addLast(open)
                continue
            }
            if (c in OPEN_TO_CLOSE) {
                if (stack.lastOrNull() != c) return null
                stack.removeLast()
                if (stack.isEmpty()) return i
            }
        }
        return null
    }

    private fun applyPattern(input: String, pattern: TitleFilterPattern): String = when (pattern.type) {
        TitleFilterPatternType.PREFIX -> stripLiteralPrefix(input, pattern.pattern)
        TitleFilterPatternType.SUFFIX -> stripLiteralSuffix(input, pattern.pattern)
        TitleFilterPatternType.REGEX -> stripRegex(input, pattern.pattern)
    }

    private fun stripLiteralPrefix(input: String, literal: String): String {
        if (literal.isEmpty()) return input
        var current = input
        var passes = 0
        while (passes < MAX_PATTERN_PASSES && current.startsWith(literal)) {
            val next = current.removePrefix(literal).trimStart()
            if (next == current) break
            current = next
            passes++
        }
        return current
    }

    private fun stripLiteralSuffix(input: String, literal: String): String {
        if (literal.isEmpty()) return input
        var current = input
        var passes = 0
        while (passes < MAX_PATTERN_PASSES && current.endsWith(literal)) {
            val next = current.removeSuffix(literal).trimEnd()
            if (next == current) break
            current = next
            passes++
        }
        return current
    }

    private fun stripRegex(input: String, regexText: String): String {
        val regex = try {
            Regex(regexText)
        } catch (_: Exception) {
            return input
        }
        var current = input
        var passes = 0
        while (passes < MAX_PATTERN_PASSES) {
            val next = try {
                regex.replace(current, "")
            } catch (_: Exception) {
                return current
            }
            if (next == current) break
            current = next
            passes++
        }
        return current.trim()
    }
}
