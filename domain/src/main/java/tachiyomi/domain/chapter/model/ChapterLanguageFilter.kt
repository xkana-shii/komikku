package tachiyomi.domain.chapter.model

// KNS -->
/**
 * Whether the chapter passes an entry's language filter, by the rule the database queries use: no included
 * languages means every language, and a chapter that names no language always shows.
 */
fun Chapter.matchesLanguageFilter(includedLanguages: Set<String>): Boolean {
    val language = language
    return includedLanguages.isEmpty() || language == null || language in includedLanguages
}
// KNS <--
