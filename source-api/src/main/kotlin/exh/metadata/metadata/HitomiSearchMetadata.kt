package exh.metadata.metadata

import android.content.Context
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import eu.kanade.tachiyomi.source.model.copy
import exh.metadata.MetadataUtil
import exh.util.nullIfEmpty
import kotlinx.serialization.Serializable
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * SY-specific file
 */
@Serializable
class HitomiSearchMetadata : RaisedSearchMetadata() {
    var url get() = hlId?.let { urlFromHlId(it) }
        set(a) {
            a?.let {
                hlId = hlIdFromUrl(a)
            }
        }

    var hlId: String? = null

    var uploader: String? = null

    var title by titleDelegate(TITLE_TYPE_MAIN)

    var thumbnailUrl: String? = null

    var artists: List<String> = emptyList()

    var genre: String? = null

    var language: String? = null

    var uploadDate: Long? = null

    var pages: Int? = null

    var pageHashes: List<String> = emptyList()

    override fun createMangaInfo(manga: SManga): SManga {
        val cover = thumbnailUrl

        val title = title

        // Copy tags -> genres
        val genres = tagsToGenreString()

        val artist = artists.joinToString()

        return manga.copy(
            // KUN -->
            // A gallery id is the identity: listings, URL imports and gallery pages all collapse
            // to the same canonical URL, so a library entry matches whichever form the source
            // lists today.
            url = hlId?.let { urlFromHlId(it) } ?: manga.url,
            // KUN <--
            thumbnail_url = cover ?: manga.thumbnail_url,
            title = title ?: manga.title,
            genre = genres,
            artist = artist,
            status = SManga.COMPLETED,
            description = "",
            updateStrategy = UpdateStrategy.ONLY_FETCH_ONCE,
        )
    }

    override fun getExtraInfoPairs(context: Context): List<Pair<String, String>> {
        return with(context) {
            listOfNotNull(
                getItem(hlId) { stringResource(SYMR.strings.id) },
                getItem(title) { stringResource(MR.strings.title) },
                getItem(thumbnailUrl) { stringResource(SYMR.strings.thumbnail_url) },
                getItem(artists.nullIfEmpty(), { it.joinToString() }) { stringResource(SYMR.strings.artist) },
                getItem(genre) { stringResource(SYMR.strings.genre) },
                getItem(language) { stringResource(SYMR.strings.language) },
                getItem(
                    uploadDate,
                    {
                        MetadataUtil.EX_DATE_FORMAT.format(
                            ZonedDateTime.ofInstant(Instant.ofEpochSecond(it), ZoneId.systemDefault()),
                        )
                    },
                ) {
                    stringResource(SYMR.strings.date_posted)
                },
            )
        }
    }

    companion object {
        private const val TITLE_TYPE_MAIN = 0

        const val TAG_TYPE_DEFAULT = 0

        const val BASE_URL = "https://hitomi.la"

        // KUN -->
        // Hitomi's URLs drift between /manga/<slug>-<id>.html (listings),
        // /manga/<id>.html (URL import) and /galleries/<id>.html (canonical). All of them, with or
        // without a host, query, fragment or trailing slash, name the same numeric gallery id. The
        // slug may itself contain dots, so only the trailing `.html` extension is stripped.
        fun hlIdFromUrl(url: String): String? {
            val path = url.substringBefore('#').substringBefore('?').trimEnd('/')
            val segment = path.substringAfterLast('/')
            if (segment.isEmpty()) return null
            val withoutHtml = if (segment.endsWith(".html", ignoreCase = true)) {
                segment.dropLast(".html".length)
            } else {
                segment
            }
            val id = withoutHtml.substringAfterLast('-')
            return id.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
        }

        fun canonicalUrlOrNull(url: String): String? {
            if (!isHitomiUrl(url)) return null
            return hlIdFromUrl(url)?.let(::urlFromHlId)
        }

        private fun isHitomiUrl(url: String): Boolean {
            val normalized = url.substringBefore('#').substringBefore('?')
            val withHost = normalized.substringAfter("://", missingDelimiterValue = "")
            if (withHost.isNotEmpty()) {
                val host = withHost.substringBefore('/').lowercase()
                return host == "hitomi.la" || host == "www.hitomi.la"
            }
            return normalized.startsWith("/manga/") ||
                normalized.startsWith("/galleries/") ||
                normalized.startsWith("/reader/") ||
                normalized.startsWith("manga/") ||
                normalized.startsWith("galleries/") ||
                normalized.startsWith("reader/")
        }

        fun canonicalUrl(url: String): String = canonicalUrlOrNull(url) ?: url
        // KUN <--

        fun urlFromHlId(id: String) =
            "$BASE_URL/galleries/$id.html"
    }
}
