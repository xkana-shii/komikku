package tachiyomi.domain.manga.interactor

import tachiyomi.domain.manga.model.DuplicateKey

// KNS -->
/**
 * Decides which library entries are likely the same series as an incoming one, using more than the title text:
 *
 * - titles are compared normalized (case, accents and punctuation ignored), under every name an entry has;
 * - an identical normalized title always matches;
 * - one title containing the other only matches when the authors do not disagree, so that a short title like
 *   "Love" no longer matches every other title that contains it when it is by someone else;
 * - the other titles a source lists only match when identical, since there can be many and some are short.
 *
 * Matches through a shared tracker entry are decided by the caller.
 */
object DuplicateMatcher {

    /** Shorter titles than this are only matched when identical. */
    private const val MIN_CONTAINED_LENGTH = 3

    /**
     * Case, accents and everything but letters and digits removed. One pass without regexes: a whole library is
     * normalized for every check, and the regex version took over a second for 20,000 entries on a phone.
     */
    fun normalize(text: String): String {
        normalized[text]?.let { return it }
        if (normalized.size > MAX_CACHED_NAMES) normalized.clear()
        return normalizeUncached(text).also { normalized[text] = it }
    }

    /**
     * Library names rarely change, so their normalized form is kept for the session: after the first check, a
     * check only looks names up. Bounded, so it can never outgrow a few large libraries' worth of names.
     */
    private val normalized = java.util.concurrent.ConcurrentHashMap<String, String>()
    private const val MAX_CACHED_NAMES = 200_000

    private fun normalizeUncached(text: String): String {
        val ascii = text.all { it.code < 0x80 }
        val decomposed = if (ascii) text else java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKD)
        val lower = decomposed.lowercase()
        val out = StringBuilder(lower.length)
        var i = 0
        while (i < lower.length) {
            val cp = lower.codePointAt(i)
            if (isLetterOrNumber(cp)) out.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        return out.toString()
    }

    private fun isLetterOrNumber(cp: Int): Boolean = when (Character.getType(cp).toByte()) {
        Character.UPPERCASE_LETTER, Character.LOWERCASE_LETTER, Character.TITLECASE_LETTER,
        Character.MODIFIER_LETTER, Character.OTHER_LETTER,
        Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER,
        -> true
        else -> false
    }

    /** Splits "A, B & C" style author fields into normalized names. */
    fun normalizedAuthors(authors: Collection<String>): Set<String> {
        return authors
            .flatMap { it.split(',', '&', ';', '/') }
            .map(::normalize)
            .filter { it.isNotEmpty() }
            .toSet()
    }

    /** Titles and authors normalized once, so a whole library can be compared without redoing it per pair. */
    class Normalized(
        titles: Collection<String>,
        authors: Collection<String>,
        altTitles: Collection<String> = emptyList(),
    ) {
        val titles: Set<String> = titles.map(::normalize).filter { it.isNotEmpty() }.toSet()

        /** [titles] and the other titles, compared for equality only. */
        val names: Set<String> = if (altTitles.isEmpty()) {
            this.titles
        } else {
            altTitles.map(::normalize).filterTo(this.titles.toMutableSet()) { it.isNotEmpty() }
        }
        val authors: Set<String> = normalizedAuthors(authors)
    }

    /** A library entry with its names already normalized. */
    class Candidate(val id: Long, val names: Normalized) {
        constructor(key: DuplicateKey) : this(key.id, normalizedKey(key))
    }

    /** A library entry's names, normalized once per session while they do not change. */
    private fun normalizedKey(key: DuplicateKey): Normalized {
        normalizedKeys[key]?.let { return it }
        if (normalizedKeys.size > MAX_CACHED_NAMES) normalizedKeys.clear()
        return Normalized(key.titles, key.authors, key.altTitles).also { normalizedKeys[key] = it }
    }

    private val normalizedKeys = java.util.concurrent.ConcurrentHashMap<DuplicateKey, Normalized>()

    fun matchLevel(
        incomingTitles: Collection<String>,
        incomingAuthors: Collection<String>,
        candidate: DuplicateKey,
    ): MatchLevel = matchLevel(
        Normalized(incomingTitles, incomingAuthors),
        Normalized(candidate.titles, candidate.authors, candidate.altTitles),
    )

    fun matchLevel(incomingNormalized: Normalized, candidate: Normalized): MatchLevel {
        val incoming = incomingNormalized.titles
        val known = candidate.titles
        if (incomingNormalized.names.isEmpty() || candidate.names.isEmpty()) return MatchLevel.NONE

        val incomingNames = incomingNormalized.authors
        val knownNames = candidate.authors
        val authorsAgree = incomingNames.isNotEmpty() && knownNames.any { it in incomingNames }
        val authorsDisagree = incomingNames.isNotEmpty() && knownNames.isNotEmpty() && !authorsAgree

        if (incomingNormalized.names.any { it in candidate.names }) {
            return if (authorsAgree) MatchLevel.EXACT_TITLE_AND_AUTHOR else MatchLevel.EXACT_TITLE
        }
        val contained = incoming.any { a ->
            known.any { b ->
                val (short, long) = if (a.length <= b.length) a to b else b to a
                short.length >= MIN_CONTAINED_LENGTH && long.contains(short)
            }
        }
        return when {
            !contained || authorsDisagree -> MatchLevel.NONE
            authorsAgree -> MatchLevel.SIMILAR_TITLE_AND_AUTHOR
            else -> MatchLevel.SIMILAR_TITLE
        }
    }

    /** Higher is a stronger match; used to put the most likely entry first. */
    enum class MatchLevel(val rank: Int) {
        NONE(0),
        SIMILAR_TITLE(1),
        SIMILAR_TITLE_AND_AUTHOR(2),
        EXACT_TITLE(3),
        EXACT_TITLE_AND_AUTHOR(4),
        TRACKER(5),
    }
}
// KNS <--
