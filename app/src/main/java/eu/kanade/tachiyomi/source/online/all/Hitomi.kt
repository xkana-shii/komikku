package eu.kanade.tachiyomi.source.online.all

import android.content.Context
import android.net.Uri
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.network.newCachelessCallWithProgress
import eu.kanade.tachiyomi.source.PagePreviewInfo
import eu.kanade.tachiyomi.source.PagePreviewPage
import eu.kanade.tachiyomi.source.PagePreviewSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.online.MetadataSource
import eu.kanade.tachiyomi.source.online.NamespaceSource
import eu.kanade.tachiyomi.source.online.UrlImportableSource
import exh.metadata.metadata.HitomiSearchMetadata
import exh.metadata.metadata.RaisedSearchMetadata
import exh.metadata.metadata.base.RaisedTag
import exh.source.DelegatedHttpSource
import exh.util.urlImportFetchSearchMangaSuspend
import komikun.hitomi.HitomiIdentity
import komikun.hitomi.HitomiUrl
import komikun.hitomi.copyWithUrl
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.CacheControl
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Response
import rx.Observable
import tachiyomi.core.common.util.lang.runAsObservable
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * SY-specific file
 */
@AssistedInject
class Hitomi(
    @Assisted delegate: HttpSource,
    val context: Context,
    // KUN -->
    // The gallery adder is resolved by the URL-import helper from the app graph.
    // KUN <--
) :
    DelegatedHttpSource(delegate),
    MetadataSource<HitomiSearchMetadata, Response>,
    UrlImportableSource,
    NamespaceSource,
    PagePreviewSource {
    @AssistedFactory
    fun interface Factory {
        fun create(delegate: HttpSource): Hitomi
    }

    override val metaClass = HitomiSearchMetadata::class
    override fun newMetaInstance() = HitomiSearchMetadata()

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        // KUN -->
        // SY passes the gallery adder in; this fork's helper resolves it from the app graph.
        val mangasPage = urlImportFetchSearchMangaSuspend(context, query) {
            super<DelegatedHttpSource>.getSearchManga(page, query, filters)
        }
        // KUN <--
        // KUN -->
        return canonicalizeMangasPage(mangasPage)
        // KUN <--
    }

    override suspend fun getPopularManga(page: Int): MangasPage =
        // KUN -->
        canonicalizeMangasPage(super.getPopularManga(page))
    // KUN <--

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        // KUN -->
        canonicalizeMangasPage(super.getLatestUpdates(page))
    // KUN <--

    override val overridesMangaDetails = true

    // KUN -->
    // Read from the preview/Coil threads as well as the detail fetch.
    @Volatile private var cachedCdnDomain: String? = null

    @Volatile private var cdnDomainFetchedAt: Long = 0
    // KUN <--

    private suspend fun resolveCdnDomain(): String {
        val cached = cachedCdnDomain
        if (cached != null && (System.currentTimeMillis() - cdnDomainFetchedAt) < 3600_000L) {
            return cached
        }
        return try {
            val commonJs = client.newCall(GET("https://hitomi.la/common.js", headers)).awaitSuccess()
                .use { it.body.string() }
            val domain = Regex("domain2\\s*=\\s*'([^']+)'").find(commonJs)?.groupValues?.get(1)
                ?: DEFAULT_CDN_DOMAIN
            cachedCdnDomain = domain
            cdnDomainFetchedAt = System.currentTimeMillis()
            domain
        } catch (_: Exception) {
            cachedCdnDomain ?: DEFAULT_CDN_DOMAIN
        }
    }

    @Deprecated("Use the 1.x API instead", replaceWith = ReplaceWith("getMangaDetails"))
    override fun fetchMangaDetails(manga: SManga): Observable<SManga> {
        return runAsObservable {
            // KUN -->
            // parseToManga's result is post-processed below: the metadata keeps the preview carrier
            // URL (a hash on the loopback host, resolved by fetchPreviewImage), while the cover has
            // to point at the real thumbnail host, which is only known here.
            val parsed = parseToManga(manga, fetchGallery(manga))
            parsed.thumbnailUrl()
                ?.let { resolveThumbnailUrl(it) }
                ?.let { parsed.thumbnail_url = it }
            // KUN <--
            parsed
        }
    }

    // KUN -->
    private fun SManga.thumbnailUrl(): String? = thumbnail_url?.toHttpUrlOrNull()?.fragment

    /** The gallery's `galleries/<id>.js` payload, which is what [parseIntoMetadata] decodes. */
    private suspend fun fetchGallery(manga: SManga): Response {
        val cdnDomain = resolveCdnDomain()
        refreshGgScript()
        // KUN -->
        // Handles both the extension's `/manga/<slug>-<id>.html` and the `/galleries/<id>.html`
        // form that URL import stores (no slug there, so substringAfterLast("-") did not work).
        val id = HitomiSearchMetadata.hlIdFromUrl(manga.url)
            ?: throw IllegalArgumentException("No Hitomi gallery id in ${manga.url}")
        // KUN <--
        return client.newCall(GET("https://ltn.$cdnDomain/galleries/$id.js", headers)).awaitSuccess()
    }
    // KUN <--

    override suspend fun parseIntoMetadata(metadata: HitomiSearchMetadata, input: Response) {
        val gallery = jsonParser.decodeFromString<Gallery>(
            input.body.string().substringAfter("var galleryinfo = ").trim(),
        )

        with(metadata) {
            hlId = gallery.id?.toString() ?: gallery.galleryurl.let { HitomiSearchMetadata.hlIdFromUrl(it) }

            tags.clear()

            title = gallery.title

            artists = gallery.artists?.map { it.artist } ?: emptyList()
            tags += artists.map { RaisedTag("artist", it, HitomiSearchMetadata.TAG_TYPE_DEFAULT) }

            gallery.groups?.forEach { group ->
                tags += RaisedTag("group", group.group, HitomiSearchMetadata.TAG_TYPE_DEFAULT)
            }

            genre = gallery.type
            genre?.let {
                tags += RaisedTag("genre", it, RaisedSearchMetadata.TAG_TYPE_VIRTUAL)
            }

            gallery.parodys?.forEach { parody ->
                tags += RaisedTag("series", parody.parody, HitomiSearchMetadata.TAG_TYPE_DEFAULT)
            }

            language = gallery.language
            language?.let {
                tags += RaisedTag("language", it, RaisedSearchMetadata.TAG_TYPE_VIRTUAL)
            }

            gallery.characters?.forEach { character ->
                tags += RaisedTag("character", character.character, HitomiSearchMetadata.TAG_TYPE_DEFAULT)
            }

            gallery.tags?.forEach { tag ->
                val ns = when {
                    tag.female?.content == "1" -> "female"
                    tag.male?.content == "1" -> "male"
                    else -> "misc"
                }
                tags += RaisedTag(ns, tag.tag, HitomiSearchMetadata.TAG_TYPE_DEFAULT)
            }

            pages = gallery.files.size

            thumbnailUrl = gallery.files.firstOrNull()?.let {
                HttpUrl.Builder()
                    .scheme("https")
                    .host(IMAGE_LOOPBACK_HOST)
                    .addQueryParameter(IMAGE_THUMBNAIL, "true")
                    .addQueryParameter(IMAGE_GIF, it.isGif.toString())
                    .fragment(it.hash)
                    .build()
                    .toString()
            }

            pageHashes = gallery.files.map { it.hash }

            uploadDate = try {
                DATE_FORMAT.parse(gallery.date.substringBeforeLast("-"))?.time?.let { it / 1000 }
            } catch (_: Exception) {
                null
            }
        }
    }

    @Serializable
    data class Gallery(
        val id: Int? = null,
        val galleryurl: String,
        val title: String,
        val date: String,
        val type: String? = null,
        val language: String? = null,
        val tags: List<Tag>? = null,
        val artists: List<Artist>? = null,
        val groups: List<Group>? = null,
        val characters: List<Character>? = null,
        val parodys: List<Parody>? = null,
        val files: List<ImageFile>,
    )

    @Serializable
    data class Tag(
        val female: JsonPrimitive? = null,
        val male: JsonPrimitive? = null,
        val tag: String,
    )

    @Serializable
    data class Artist(val artist: String)

    @Serializable
    data class Group(val group: String)

    @Serializable
    data class Character(val character: String)

    @Serializable
    data class Parody(val parody: String)

    @Serializable
    class ImageFile(
        val hash: String,
        private val name: String,
    ) {
        val isGif get() = name.endsWith(".gif") || name.endsWith(".webp")
    }

    override val matchingHosts = listOf(
        "hitomi.la",
        // KUN -->: the manifest also claims the www host
        "www.hitomi.la",
        // KUN <--
    )

    override suspend fun mapUrlToMangaUrl(uri: Uri): String? {
        // KUN -->
        // The manifest claims hitomi.la and www.hitomi.la, and every Hitomi type path names a
        // gallery; the shared parser owns the allowed host/path/id rules.
        return HitomiUrl.canonicalUrlOrNull(uri.toString())
        // KUN <--
    }

    // KUN -->
    /**
     * URL import strips the host from the mapped URL; the canonical gallery URL keeps it so the
     * stored identity is the same one the listings and the database migration produce.
     */
    override fun cleanMangaUrl(url: String): String =
        HitomiUrl.canonicalUrlOrNull(url) ?: super.cleanMangaUrl(url)

    override fun getMangaUrl(manga: SManga): String =
        HitomiUrl.canonicalUrlOrNull(manga.url) ?: super.getMangaUrl(manga)

    /**
     * The delegated Hitomi extension derives the gallery id with
     * `url.substringAfterLast("-").substringBefore(".")`, which a slugless canonical URL cannot
     * satisfy. Only the form handed to the delegate is rewritten; the returned details stay
     * canonical.
     */
    private fun SManga.withDelegateGalleryUrl(): SManga {
        val delegateUrl = delegateGalleryUrl(url) ?: return this
        return copyWithUrl(delegateUrl)
    }

    private fun SManga.withCanonicalGalleryUrl(): SManga {
        val canonical = HitomiUrl.canonicalUrlOrNull(url) ?: return this
        return copyWithUrl(canonical)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val update = super.getMangaUpdate(
            manga.withDelegateGalleryUrl(),
            chapters,
            fetchDetails,
            fetchChapters,
        )
        val canonicalManga = manga.withCanonicalGalleryUrl()
        val related: (suspend () -> List<SManga>)? = update.related?.let { sourceRelated ->
            suspend { sourceRelated().map { it.withCanonicalGalleryUrl() } }
        }
        return SMangaUpdate(
            manga = { if (fetchDetails) update.manga().withCanonicalGalleryUrl() else canonicalManga },
            chapters = { update.chapters() },
            related = related,
        )
    }

    override suspend fun fetchRelatedMangaList(manga: SManga): List<SManga> =
        super<DelegatedHttpSource>.fetchRelatedMangaList(manga.withDelegateGalleryUrl())
            .map { it.withCanonicalGalleryUrl() }

    @Deprecated(
        "The helper functions are inherently limiting and hides the underlying implementation. " +
            "Source developers should make their own implementation according to their needs.",
    )
    override fun mangaDetailsRequest(manga: SManga) =
        super<DelegatedHttpSource>.mangaDetailsRequest(manga.withDelegateGalleryUrl())

    @Deprecated("Use the combined suspend API instead", replaceWith = ReplaceWith("getMangaUpdate"))
    override fun fetchChapterList(manga: SManga) =
        super<DelegatedHttpSource>.fetchChapterList(manga.withDelegateGalleryUrl())

    @Deprecated("All modifications should be done when constructing the chapter")
    override fun prepareNewChapter(chapter: SChapter, manga: SManga) {
        super<DelegatedHttpSource>.prepareNewChapter(chapter, manga.withDelegateGalleryUrl())
    }
    // KUN <--

    override suspend fun getPagePreviewList(manga: SManga, chapters: List<SChapter>, page: Int): PagePreviewPage {
        val metadata = fetchOrLoadMetadata(manga) {
            // KUN -->
            // mangaDetailsRequest is the delegate's HTML gallery page; parseIntoMetadata decodes the
            // extension's `galleries/<id>.js` payload.
            fetchGallery(manga)
            // KUN <--
        }
        return PagePreviewPage(
            page,
            metadata.pageHashes.mapIndexed { index, hash ->
                PagePreviewInfo(
                    index + 1,
                    imageUrl = HttpUrl.Builder()
                        .scheme("https")
                        .host(IMAGE_LOOPBACK_HOST)
                        .addQueryParameter(IMAGE_THUMBNAIL, "true")
                        .fragment(hash)
                        .build()
                        .toString(),
                )
            },
            false,
            1,
        )
    }

    override suspend fun fetchPreviewImage(page: PagePreviewInfo, cacheControl: CacheControl?): Response {
        val hash = page.imageUrl.toHttpUrl().fragment
            ?: throw IllegalStateException("No hash in preview URL: ${page.imageUrl}")
        val url = resolveThumbnailUrl(hash)
        return client.newCachelessCallWithProgress(
            if (cacheControl != null) {
                GET(url, headers, cache = cacheControl)
            } else {
                GET(url, headers)
            },
            page,
        ).awaitSuccess()
    }

    // gg.js state (cached 60s, same as extension)
    @Volatile private var ggScriptLastRetrieval: Long = 0

    @Volatile private var ggSubdomainOffsetDefault = 0

    @Volatile private var ggSubdomainOffsetMap: Map<Int, Int> = emptyMap()

    private suspend fun refreshGgScript() {
        if (ggScriptLastRetrieval != 0L && (ggScriptLastRetrieval + 60_000) > System.currentTimeMillis()) return
        val cdnDomain = resolveCdnDomain()
        val ggScript = client.newCall(
            GET("https://ltn.$cdnDomain/gg.js?_=${System.currentTimeMillis()}", headers),
        ).awaitSuccess().use { it.body.string() }

        ggSubdomainOffsetDefault = Regex("var o = (\\d)").find(ggScript)?.groupValues?.get(1)?.toInt() ?: 0
        val o = Regex("o = (\\d); break;").find(ggScript)?.groupValues?.get(1)?.toInt() ?: 0
        ggSubdomainOffsetMap = Regex("case (\\d+):").findAll(ggScript).associate {
            it.groupValues[1].toInt() to o
        }
        ggScriptLastRetrieval = System.currentTimeMillis()
    }

    private fun imageIdFromHash(hash: String): Int {
        val match = Regex("(..)(.)$").find(hash) ?: return 0
        return (match.groupValues[2] + match.groupValues[1]).toInt(16)
    }

    private fun thumbPathFromHash(hash: String): String =
        hash.replace(Regex("""^.*(..)(.)$"""), "$2/$1")

    // KUN -->
    // suspend because the CDN domain and the gg.js offsets are only known after a detail fetch, and
    // previews can be opened straight from a gallery.
    private suspend fun resolveThumbnailUrl(hash: String): String {
        refreshGgScript()
        // KUN <--
        val cdnDomain = cachedCdnDomain ?: DEFAULT_CDN_DOMAIN
        val imageId = imageIdFromHash(hash)
        val offset = ggSubdomainOffsetMap[imageId] ?: ggSubdomainOffsetDefault
        val subDomain = "${'a' + offset}tn"
        return "https://$subDomain.$cdnDomain/avifsmalltn/${thumbPathFromHash(hash)}/$hash.avif"
    }

    companion object {
        // KUN -->
        // Compatibility alias; the shared helper owns the ids.
        val HITOMI_SOURCE_IDS = HitomiIdentity.SOURCE_IDS
        // KUN <--

        private const val IMAGE_LOOPBACK_HOST = "127.0.0.1"
        private const val IMAGE_THUMBNAIL = "is_thumbnail"
        private const val IMAGE_GIF = "is_gif"
        private const val DEFAULT_CDN_DOMAIN = "gold-usergeneratedcontent.net"

        private val jsonParser = Json {
            ignoreUnknownKeys = true
        }

        // KUN -->
        /** Canonicalises every listing entry's URL to the gallery form. */
        fun canonicalizeMangasPage(page: MangasPage): MangasPage = MangasPage(
            page.mangas.onEach {
                it.initialized = false
                it.url = HitomiUrl.canonicalUrl(it.url)
            },
            page.hasNextPage,
        )

        /**
         * The delegate resolves a gallery id with `substringAfterLast("-")`, which a slugless
         * canonical URL cannot satisfy. Returns the form handed to the delegate only.
         */
        fun delegateGalleryUrl(url: String): String? = HitomiUrl.delegateGalleryUrl(url)
        // KUN <--

        private val DATE_FORMAT by lazy {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ENGLISH)
        }
    }
}
