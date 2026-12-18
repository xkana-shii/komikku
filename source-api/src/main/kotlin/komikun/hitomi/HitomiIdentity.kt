// SPDX-License-Identifier: Apache-2.0
package komikun.hitomi

/**
 * Shared identity rules for the delegated Hitomi sources.
 *
 * The Hitomi extension family ships one source per language plus the pre-delegation in-app id.
 * The extension family (the 26 delegated ids) is what a source lookup matches; the canonical ids
 * additionally include the old in-app id, which restore/migration code still has to recognize and
 * map to the first delegated source.
 */
object HitomiIdentity {

    /** The delegated Hitomi extension source ids, in the order the first entry is "all". */
    val SOURCE_IDS: List<Long> = listOf(
        690123758188633713L, // all
        8758194323514078879L, // en
        1151065481637272954L, // id
        6508906416202704914L, // jv
        6511868096744396893L, // ca
        4174246577531268343L, // ceb
        6252839110189358321L, // cs
        846229581721942637L, // da
        3527959698638681794L, // de
        3137387913459348191L, // et
        4675241818028365305L, // es
        2806629479137588090L, // eo
        2485667029890093714L, // fr
        6889006204051558344L, // it
        1934919967422980093L, // hi
        5925216506653833737L, // hu
        721961972020678864L, // pl
        5342308195627947507L, // pt
        3818599797217502124L, // vi
        5379755699214980223L, // tr
        3909280091773603050L, // ru
        4074034220834832549L, // uk
        6776904750010591906L, // ar
        9053782715781498920L, // ko
        1859528116737393976L, // zh
        7152495211541141858L, // ja
    )

    /** The pre-delegation in-app Hitomi source id; `exh.source.HITOMI_OLD_ID` aliases this. */
    const val OLD_SOURCE_ID: Long = 6910L

    /** The delegated extension family. */
    val FAMILY_SOURCE_IDS: List<Long> = SOURCE_IDS

    /** Every id that identifies Hitomi for canonicalization/identity, including [OLD_SOURCE_ID]. */
    val CANONICAL_SOURCE_IDS: List<Long> = SOURCE_IDS + OLD_SOURCE_ID

    private val SOURCE_ID_SET = SOURCE_IDS.toSet()
    private val CANONICAL_SOURCE_ID_SET = CANONICAL_SOURCE_IDS.toSet()

    /** True for every delegated Hitomi id and for [OLD_SOURCE_ID]. */
    fun isHitomiSourceId(id: Long): Boolean = id in CANONICAL_SOURCE_ID_SET

    /** True only for the delegated extension ids, not the old in-app id. */
    fun isHitomiFamilySourceId(id: Long): Boolean = id in SOURCE_ID_SET

    /** Maps [OLD_SOURCE_ID] to the first delegated source id; every other id is unchanged. */
    fun delegatedSourceId(id: Long): Long = if (id == OLD_SOURCE_ID) SOURCE_IDS.first() else id

    /** Alias of [delegatedSourceId] for source-id normalization call sites. */
    fun normalizeSourceId(id: Long): Long = delegatedSourceId(id)

    /**
     * Normalizes a `(sourceId, url)` pair: maps the old id to the first delegated id and
     * canonicalizes the gallery URL only for Hitomi ids. Unparseable and non-Hitomi URLs are left
     * untouched.
     */
    fun normalizeIdentity(sourceId: Long, url: String): Pair<Long, String> {
        val normalizedSourceId = normalizeSourceId(sourceId)
        val normalizedUrl = if (isHitomiSourceId(sourceId)) {
            HitomiUrl.canonicalUrl(url)
        } else {
            url
        }
        return normalizedSourceId to normalizedUrl
    }
}

/**
 * One parser/canonicalizer for every URL form Hitomi uses for a gallery.
 *
 * Listings, URL imports and gallery pages all name the same numeric gallery id; the type path
 * (`doujinshi`, `imageset`, `cg`, `artistcg`, `gamecg`, `cosplay`, `manga`, `galleries`, `reader`)
 * only says which section serves the page. The canonical form is the slugless
 * `https://hitomi.la/galleries/<id>.html`.
 */
object HitomiUrl {

    const val BASE_URL = "https://hitomi.la"

    private val GALLERY_TYPES = setOf(
        "doujinshi",
        "imageset",
        "cg",
        "artistcg",
        "gamecg",
        "cosplay",
        "manga",
        "galleries",
        "reader",
    )

    private val HITOMI_HOSTS = setOf("hitomi.la", "www.hitomi.la")

    /** Extracts the numeric gallery id, or null when the URL is not a Hitomi gallery URL. */
    fun hlIdFromUrl(url: String): String? {
        val path = galleryPath(url) ?: return null
        val segments = path.split('/').filter { it.isNotEmpty() }
        if (segments.size != 2) return null
        if (segments[0].lowercase() !in GALLERY_TYPES) return null

        val file = segments[1]
        val withoutHtml = if (file.endsWith(".html", ignoreCase = true)) {
            file.dropLast(".html".length)
        } else {
            file
        }
        val id = withoutHtml.substringAfterLast('-')
        return id.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
    }

    fun canonicalUrlOrNull(url: String): String? = hlIdFromUrl(url)?.let(::urlFromHlId)

    fun canonicalUrl(url: String): String = canonicalUrlOrNull(url) ?: url

    fun urlFromHlId(id: String): String = "$BASE_URL/galleries/$id.html"

    /** Canonicalizes [url] only when [sourceId] is a Hitomi id (including the old id). */
    fun canonicalizeUrlForSource(sourceId: Long, url: String): String =
        if (HitomiIdentity.isHitomiSourceId(sourceId)) canonicalUrl(url) else url

    /** Canonicalizes [url] when any of [sourceIds] is a Hitomi id (including the old id). */
    fun canonicalizeUrlForSources(sourceIds: Iterable<Long>, url: String): String =
        if (sourceIds.any { HitomiIdentity.isHitomiSourceId(it) }) canonicalUrl(url) else url

    /**
     * The form the delegated Hitomi extension accepts: its gallery id parser reads
     * `substringAfterLast("-")`, so a slugless canonical URL cannot be handed to it directly.
     * This is for request/gallery URLs only — never chapter, page or image URLs.
     */
    fun delegateGalleryUrl(url: String): String? {
        val id = hlIdFromUrl(url) ?: return null
        return "/manga/gallery-$id.html"
    }

    /** [delegateGalleryUrl] for Hitomi source ids only; null for any other source. */
    fun delegateGalleryUrlForSource(sourceId: Long, url: String): String? =
        if (HitomiIdentity.isHitomiSourceId(sourceId)) delegateGalleryUrl(url) else null

    private fun galleryPath(url: String): String? {
        if (url.isEmpty()) return null
        val normalized = url.substringBefore('#').substringBefore('?')
        val schemeIndex = normalized.indexOf("://")
        if (schemeIndex >= 0) {
            val authorityAndPath = normalized.substring(schemeIndex + 3)
            val slash = authorityAndPath.indexOf('/')
            if (slash < 0) return null
            val host = authorityAndPath.substring(0, slash).lowercase()
            if (host !in HITOMI_HOSTS) return null
            return authorityAndPath.substring(slash)
        }
        return normalized
    }
}
