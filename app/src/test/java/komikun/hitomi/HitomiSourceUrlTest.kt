// SPDX-License-Identifier: Apache-2.0
// KUN -->
package komikun.hitomi

import android.content.Context
import android.net.Uri
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.online.all.Hitomi
import exh.metadata.metadata.HitomiSearchMetadata
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import java.io.File

/**
 * Listing/popular/latest pages all collapse their entries to the canonical gallery URL, and the
 * delegate handoff rewrites only the request form while the stored details stay canonical.
 */
class HitomiSourceUrlTest {

    @Test
    fun `listing pages canonicalise every entry and preserve page state`() {
        val page = MangasPage(
            mangas = listOf(
                SManga.create().apply {
                    url = "/manga/some-slug-123.html"
                    initialized = true
                },
                SManga.create().apply {
                    url = "https://www.hitomi.la/manga/456.html?x=1#frag"
                    initialized = true
                },
                SManga.create().apply {
                    url = "/manga/foo.bar-789.html"
                    initialized = true
                },
            ),
            hasNextPage = true,
        )

        val canonical = Hitomi.canonicalizeMangasPage(page)

        canonical.hasNextPage shouldBe true
        canonical.mangas.map { it.url } shouldBe listOf(
            "https://hitomi.la/galleries/123.html",
            "https://hitomi.la/galleries/456.html",
            "https://hitomi.la/galleries/789.html",
        )
        canonical.mangas.forEach { it.initialized shouldBe false }
    }

    @Test
    fun `delegate gallery url rewrites only the request while the canonical url round trips`() {
        val canonical = "https://hitomi.la/galleries/123.html"

        listOf(
            canonical,
            "/manga/some-slug-123.html",
            "/manga/foo.bar-123.html",
            "/doujinshi/some-slug-123.html",
            "/imageset/some-slug-123.html",
            "/cg/some-slug-123.html",
            "/artistcg/some-slug-123.html",
            "/gamecg/some-slug-123.html",
            "/cosplay/some-slug-123.html",
            "/reader/123.html",
            "https://www.hitomi.la/galleries/123.html?x=1#f",
        ).forEach { url ->
            val delegated = Hitomi.delegateGalleryUrl(url)!!
            delegated shouldBe "/manga/gallery-123.html"
            HitomiSearchMetadata.canonicalUrl(delegated) shouldBe canonical
        }
        Hitomi.delegateGalleryUrl("/manga/not-a-number.html") shouldBe null
    }

    @Test
    fun `map url to manga url accepts every hitomi gallery type path`(): Unit = runBlocking {
        val source = Hitomi(mockk<HttpSource>(relaxed = true), mockk<Context>(relaxed = true))

        listOf(
            "/doujinshi/some-slug-123.html",
            "/imageset/some-slug-123.html",
            "/cg/some-slug-123.html",
            "/artistcg/some-slug-123.html",
            "/gamecg/some-slug-123.html",
            "/cosplay/some-slug-123.html",
            "/manga/some-slug-123.html",
            "/galleries/123.html",
            "/reader/123.html",
            "https://www.hitomi.la/gamecg/some-slug-123.html?x=1#f",
        ).forEach { url ->
            val uri = uriOf(url)
            source.mapUrlToMangaUrl(uri) shouldBe "https://hitomi.la/galleries/123.html"
        }

        val rejected = listOf(
            "https://example.com/galleries/123.html",
            "https://hitomi.la/foo/123.html",
            "/123.html",
            "/manga/not-a-number.html",
        )
        rejected.forEach { url ->
            val uri = uriOf(url)
            source.mapUrlToMangaUrl(uri) shouldBe null
        }
    }

    private fun uriOf(url: String): Uri {
        val uri = mockk<Uri>(relaxed = true)
        every { uri.toString() } returns url
        return uri
    }

    @Test
    fun `related mangas translate input to the delegate form and canonicalize returned urls`(): Unit = runBlocking {
        var requestedUrl: String? = null
        val delegate = mockk<HttpSource>(relaxed = true) {
            every { versionId } returns 1
            every { lang } returns "en"
            coEvery { fetchRelatedMangaList(any()) } answers {
                requestedUrl = firstArg<SManga>().url
                listOf(
                    SManga.create().apply { url = "/doujinshi/rel-456.html" },
                    SManga.create().apply { url = "https://www.hitomi.la/imageset/rel-789.html?x=1#f" },
                    SManga.create().apply { url = "/not/a/hitomi/url" },
                )
            }
        }
        val source = Hitomi(delegate, mockk<Context>(relaxed = true))

        val related = source.fetchRelatedMangaList(
            SManga.create().apply { url = "https://hitomi.la/galleries/123.html" },
        )

        requestedUrl shouldBe "/manga/gallery-123.html"
        related.map { it.url } shouldBe listOf(
            "https://hitomi.la/galleries/456.html",
            "https://hitomi.la/galleries/789.html",
            "/not/a/hitomi/url",
        )
    }

    @Test
    fun `get manga update translates delegate input and preserves lazy canonicalized related`(): Unit = runBlocking {
        var requestedUrl: String? = null
        var relatedInvoked = false
        val delegate = mockk<HttpSource>(relaxed = true) {
            every { versionId } returns 1
            every { lang } returns "en"
            coEvery { getMangaUpdate(any(), any(), false, true) } answers {
                val input = firstArg<SManga>()
                requestedUrl = input.url
                SMangaUpdate(
                    input,
                    { emptyList() },
                    {
                        relatedInvoked = true
                        listOf(
                            SManga.create().apply { url = "/cosplay/related-456.html" },
                        )
                    },
                )
            }
        }
        val source = Hitomi(delegate, mockk<Context>(relaxed = true))

        val update = source.getMangaUpdate(
            SManga.create().apply { url = "https://hitomi.la/galleries/123.html" },
            emptyList(),
            fetchDetails = false,
            fetchChapters = true,
        )

        requestedUrl shouldBe "/manga/gallery-123.html"
        update.manga().url shouldBe "https://hitomi.la/galleries/123.html"
        relatedInvoked shouldBe false
        update.related!!().single().url shouldBe "https://hitomi.la/galleries/456.html"
        relatedInvoked shouldBe true
    }

    @Test
    fun `get manga update without details canonicalises the returned manga url`(): Unit = runBlocking {
        val delegate = mockk<HttpSource>(relaxed = true) {
            every { versionId } returns 1
            every { lang } returns "en"
        }
        val source = Hitomi(delegate, mockk<Context>(relaxed = true))
        val manga = SManga.create().apply { url = "/manga/some-slug-123.html" }

        val update = source.getMangaUpdate(manga, emptyList(), fetchDetails = false, fetchChapters = false)

        update.manga().url shouldBe "https://hitomi.la/galleries/123.html"
    }

    @Test
    fun `get manga update with details canonicalises the returned manga url`(): Unit = runBlocking {
        val requested = mutableListOf<String>()
        val fakeClient = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requested += request.url.toString()
            val path = request.url.encodedPath
            val body = when {
                path == "/common.js" -> "domain2 = 'cdn.test';"
                path == "/gg.js" -> "var o = 1;"
                path == "/galleries/123.js" ->
                    """var galleryinfo = {"id":123,""" +
                        """"galleryurl":"https://hitomi.la/galleries/123.html","title":"Gallery title",""" +
                        """"date":"2024-01-02 03:04:05","type":"doujinshi","language":"english",""" +
                        """"artists":[{"artist":"Artist"}],"files":[{"hash":"abcdef1234567890","name":"1.jpg"}]}"""
                else -> error("unexpected request: $request")
            }
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body.toResponseBody("application/javascript".toMediaType()))
                .build()
        }.build()
        val delegate = mockk<HttpSource>(relaxed = true) {
            every { versionId } returns 1
            every { lang } returns "en"
            every { client } returns fakeClient
            every { headers } returns Headers.Builder().build()
        }
        val source = Hitomi(delegate, mockk<Context>(relaxed = true))
        val manga = SManga.create().apply { url = "/manga/some-slug-123.html" }

        val update = source.getMangaUpdate(manga, emptyList(), fetchDetails = true, fetchChapters = false)

        update.manga().url shouldBe "https://hitomi.la/galleries/123.html"
        update.manga().title shouldBe "Gallery title"
        (requested.any { it.endsWith("/galleries/123.js") }) shouldBe true
    }

    @Test
    fun `wrapper translates details chapter list and new chapter inputs and leaves chapter urls untouched`() =
        runBlocking {
            var detailsRequestManga: SManga? = null
            var chapterListManga: SManga? = null
            var preparedManga: SManga? = null
            var preparedChapter: SChapter? = null
            var delegateChapterUrl: String? = null
            val delegate = mockk<HttpSource>(relaxed = true) {
                every { versionId } returns 1
                every { lang } returns "en"
                every { mangaDetailsRequest(any()) } answers {
                    detailsRequestManga = firstArg()
                    Request.Builder().url("https://hitomi.la/manga/gallery-124.html").build()
                }
                coEvery { getMangaUpdate(any(), any(), false, true) } answers {
                    val input = firstArg<SManga>()
                    chapterListManga = input
                    SMangaUpdate(
                        input,
                        { listOf(SChapter.create().apply { url = "/reader/124.html" }) },
                        null,
                    )
                }
                every { prepareNewChapter(any(), any()) } answers {
                    preparedChapter = firstArg()
                    preparedManga = secondArg()
                }
                every { getChapterUrl(any()) } answers {
                    delegateChapterUrl = firstArg<SChapter>().url
                    "https://hitomi.la/reader/124.html"
                }
            }
            val source = Hitomi(delegate, mockk<Context>(relaxed = true))
            val manga = fullManga("https://hitomi.la/galleries/124.html")

            source.mangaDetailsRequest(manga)
            val detailsInput = detailsRequestManga
            (detailsInput != null) shouldBe true
            detailsInput!!.shouldBeFullManga("/manga/gallery-124.html")

            val chapters = source.fetchChapterList(manga).toBlocking().first()
            chapters.single().url shouldBe "/reader/124.html"
            val chapterInput = chapterListManga
            (chapterInput != null) shouldBe true
            chapterInput!!.shouldBeFullManga("/manga/gallery-124.html")

            val chapter = SChapter.create().apply {
                url = "/reader/124.html"
                name = "Chapter 1"
                number = "1"
            }
            source.prepareNewChapter(chapter, manga)
            val prepareInput = preparedManga
            (prepareInput != null) shouldBe true
            prepareInput!!.shouldBeFullManga("/manga/gallery-124.html")
            preparedChapter?.url shouldBe "/reader/124.html"
            preparedChapter?.name shouldBe "Chapter 1"

            source.getChapterUrl(chapter) shouldBe "https://hitomi.la/reader/124.html"
            delegateChapterUrl shouldBe "/reader/124.html"
        }

    @Test
    fun `wrapper canonicalization of a legacy url preserves every smanga field`(): Unit = runBlocking {
        val delegate = mockk<HttpSource>(relaxed = true) {
            every { versionId } returns 1
            every { lang } returns "en"
        }
        val source = Hitomi(delegate, mockk<Context>(relaxed = true))

        val update = source.getMangaUpdate(
            fullManga("/manga/some-slug-124.html"),
            emptyList(),
            fetchDetails = false,
            fetchChapters = false,
        )

        update.manga().shouldBeFullManga("https://hitomi.la/galleries/124.html")
    }

    @Test
    fun `hitomi source overrides call the canonicalisation and delegate helpers`() {
        val source = File("src/main/java/eu/kanade/tachiyomi/source/online/all/Hitomi.kt").readText()

        functionBody(source, "override suspend fun getSearchManga(")
            .shouldContainSource("""canonicalizeMangasPage\(""")
        functionBody(source, "override suspend fun getPopularManga(")
            .shouldContainSource("""canonicalizeMangasPage\(""")
        functionBody(source, "override suspend fun getLatestUpdates(")
            .shouldContainSource("""canonicalizeMangasPage\(""")
        functionBody(source, "override suspend fun mapUrlToMangaUrl(")
            .shouldContainSource("""HitomiUrl\.canonicalUrlOrNull\(""")
        functionBody(source, "override fun cleanMangaUrl(")
            .shouldContainSource("""HitomiUrl\.canonicalUrlOrNull\(""")
        functionBody(source, "override fun getMangaUrl(")
            .shouldContainSource("""HitomiUrl\.canonicalUrlOrNull\(""")
        val update = functionBody(source, "override suspend fun getMangaUpdate(")
        update.shouldContainSource("""withDelegateGalleryUrl\(\)""")
        update.shouldContainSource("""update\.manga\(\)""")
        update.shouldContainSource("""update\.related""")
        update.shouldContainSource("""withCanonicalGalleryUrl\(\)""")
        functionBody(source, "private fun SManga.withDelegateGalleryUrl(")
            .shouldContainSource("""delegateGalleryUrl\(url\)""")
        functionBody(source, "private fun SManga.withDelegateGalleryUrl(")
            .shouldContainSource("""copyWithUrl\(""")
        functionBody(source, "fun delegateGalleryUrl(url: String)")
            .shouldContainSource("""HitomiUrl\.delegateGalleryUrl\(url\)""")
        functionBody(source, "override fun mangaDetailsRequest(")
            .shouldContainSource("""withDelegateGalleryUrl\(\)""")
        functionBody(source, "override fun fetchChapterList(")
            .shouldContainSource("""withDelegateGalleryUrl\(\)""")
        functionBody(source, "override fun prepareNewChapter(")
            .shouldContainSource("""withDelegateGalleryUrl\(\)""")
        val related = functionBody(source, "override suspend fun fetchRelatedMangaList(")
        related.shouldContainSource("""withDelegateGalleryUrl\(\)""")
        related.shouldContainSource("""withCanonicalGalleryUrl\(\)""")
    }

    private fun fullManga(url: String) = SManga.create().apply {
        this.url = url
        title = "Gallery title"
        altTitles = listOf("Alt 1", "Alt 2")
        thumbnail_url = "https://cdn.example/thumb.jpg"
        banner = "https://cdn.example/banner.jpg"
        artist = "Artist"
        author = "Author"
        status = SManga.COMPLETED
        language = "ja"
        originalLanguage = "en"
        contentRating = SManga.ContentRating.Adults
        rating = SManga.Rating(score = 87, votes = 12)
        description = "Description"
        genres = listOf("Genre 1", "Genre 2")
        externalLinks = listOf(SManga.ExternalLink("Official", "https://example.official", "ja"))
        extraInfo = listOf(SManga.ExtraInfo("Key", "Value"))
        trackers = mapOf(SManga.Tracker.AniList to "tracker-id")
        stats = SManga.Stats(views = 10, likes = 20, followers = 30)
        readingMode = SManga.ReadingMode.RightToLeft
        update_strategy = UpdateStrategy.ONLY_FETCH_ONCE
        initialized = true
        memo = JsonObject(mapOf("custom" to JsonPrimitive("memorized")))
    }

    private fun SManga.shouldBeFullManga(expectedUrl: String) {
        url shouldBe expectedUrl
        title shouldBe "Gallery title"
        altTitles shouldBe listOf("Alt 1", "Alt 2")
        thumbnail_url shouldBe "https://cdn.example/thumb.jpg"
        banner shouldBe "https://cdn.example/banner.jpg"
        artist shouldBe "Artist"
        author shouldBe "Author"
        status shouldBe SManga.COMPLETED
        language shouldBe "ja"
        originalLanguage shouldBe "en"
        contentRating shouldBe SManga.ContentRating.Adults
        rating?.score shouldBe 87
        rating?.votes shouldBe 12
        description shouldBe "Description"
        genres shouldBe listOf("Genre 1", "Genre 2")
        externalLinks.single().label shouldBe "Official"
        externalLinks.single().url shouldBe "https://example.official"
        externalLinks.single().language shouldBe "ja"
        extraInfo.single().label shouldBe "Key"
        extraInfo.single().value shouldBe "Value"
        trackers shouldBe mapOf(SManga.Tracker.AniList to "tracker-id")
        stats shouldBe SManga.Stats(views = 10, likes = 20, followers = 30)
        readingMode shouldBe SManga.ReadingMode.RightToLeft
        update_strategy shouldBe UpdateStrategy.ONLY_FETCH_ONCE
        initialized shouldBe true
        memo shouldBe JsonObject(mapOf("custom" to JsonPrimitive("memorized")))
    }

    private fun functionBody(source: String, signature: String): String {
        val start = source.indexOf(signature)
        if (start < 0) fail("missing call site: $signature")
        val open = source.indexOf('{', start)
        val eq = source.indexOf('=', start)
        if (eq >= 0 && (open < 0 || eq < open)) {
            val rest = source.substring(eq)
            val nextDecl = Regex("""\n\s*(override\s|private\s|fun\s|@)""").find(rest, 1)
            val end = nextDecl?.range?.first ?: rest.length
            return source.substring(start, eq + end)
        }
        if (open < 0) fail("no block for: $signature")
        var depth = 0
        for (i in open until source.length) {
            when (source[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return source.substring(open, i + 1)
                }
            }
        }
        fail("unterminated block for: $signature")
        error("unreachable")
    }

    private infix fun String.shouldContainSource(pattern: String) {
        if (!Regex(pattern).containsMatchIn(this)) {
            fail("expected the source to contain /$pattern/")
        }
    }
}
// KUN <--
