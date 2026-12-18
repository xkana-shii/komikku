// SPDX-License-Identifier: Apache-2.0
// KUN -->
package komikun.hitomi

import android.content.Context
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.online.all.Hitomi
import exh.metadata.metadata.HitomiSearchMetadata
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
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

        Hitomi.delegateGalleryUrl(canonical) shouldBe "/manga/gallery-123.html"
        Hitomi.delegateGalleryUrl("/manga/some-slug-123.html") shouldBe "/manga/gallery-123.html"
        Hitomi.delegateGalleryUrl("/manga/foo.bar-123.html") shouldBe "/manga/gallery-123.html"
        Hitomi.delegateGalleryUrl("/manga/not-a-number.html") shouldBe null

        HitomiSearchMetadata.canonicalUrl(Hitomi.delegateGalleryUrl(canonical)!!) shouldBe canonical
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
    fun `hitomi source overrides call the canonicalisation and delegate helpers`() {
        val source = File("src/main/java/eu/kanade/tachiyomi/source/online/all/Hitomi.kt").readText()

        functionBody(source, "override suspend fun getSearchManga(")
            .shouldContainSource("""canonicalizeMangasPage\(""")
        functionBody(source, "override suspend fun getPopularManga(")
            .shouldContainSource("""canonicalizeMangasPage\(""")
        functionBody(source, "override suspend fun getLatestUpdates(")
            .shouldContainSource("""canonicalizeMangasPage\(""")
        functionBody(source, "override suspend fun mapUrlToMangaUrl(")
            .shouldContainSource("""HitomiSearchMetadata\.canonicalUrlOrNull\(""")
        functionBody(source, "override fun cleanMangaUrl(")
            .shouldContainSource("""HitomiSearchMetadata\.canonicalUrlOrNull\(""")
        functionBody(source, "override fun getMangaUrl(")
            .shouldContainSource("""HitomiSearchMetadata\.canonicalUrlOrNull\(""")
        val update = functionBody(source, "override suspend fun getMangaUpdate(")
        update.shouldContainSource("""withDelegateGalleryUrl\(\)""")
        update.shouldContainSource("""update\.manga\(\)""")
        update.shouldContainSource("""HitomiSearchMetadata\.canonicalUrl\(details\.url\)""")
        functionBody(source, "private fun SManga.withDelegateGalleryUrl(")
            .shouldContainSource("""delegateGalleryUrl\(url\)""")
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
