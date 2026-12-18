package komikun.titlefilter

import kotlinx.serialization.Serializable

@Serializable
enum class TitleFilterPatternType {
    PREFIX,
    SUFFIX,
    REGEX,
}

@Serializable
data class TitleFilterPattern(
    val type: TitleFilterPatternType,
    val pattern: String = "",
)

@Serializable
data class TitleFilterConfig(
    val stripLeadingBrackets: Boolean = false,
    val stripTrailingBrackets: Boolean = false,
    val patterns: List<TitleFilterPattern> = emptyList(),
)
