// SPDX-License-Identifier: Apache-2.0
package komikun.hitomi

import eu.kanade.tachiyomi.source.model.SManga

/**
 * Full copy of this [SManga] with [url] replaced, preserving every field.
 *
 * The top-level `SManga.copy(...)` overload only carries the legacy subset of fields, so URL
 * rewrites must use this helper instead of `copy().apply { this.url = ... }`.
 */
fun SManga.copyWithUrl(url: String): SManga {
    if (url == this.url) return this
    return SManga.create().also {
        it.url = url
        it.title = title
        it.altTitles = altTitles
        it.thumbnail_url = thumbnail_url
        it.banner = banner
        it.artist = artist
        it.author = author
        it.status = status
        it.language = language
        it.originalLanguage = originalLanguage
        it.contentRating = contentRating
        it.rating = rating
        it.description = description
        it.genres = genres
        it.externalLinks = externalLinks
        it.extraInfo = extraInfo
        it.trackers = trackers
        it.stats = stats
        it.readingMode = readingMode
        it.update_strategy = update_strategy
        it.initialized = initialized
        it.memo = memo
    }
}
