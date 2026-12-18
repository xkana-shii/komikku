package komikun.hitomi

import eu.kanade.tachiyomi.source.model.SManga
import exh.metadata.metadata.HitomiSearchMetadata
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * Hitomi's listing, URL-import and gallery URL forms all name the same numeric gallery id. Every
 * path that turns one into a stored manga URL has to emit the same canonical gallery URL, or the
 * library entry is filed under a key the listing never looks up.
 */
class HitomiUrlCanonicalizationTest {

    private val canonical = "https://hitomi.la/galleries/12345.html"

    @Test
    fun `every legacy hitomi url form canonicalises to the same gallery url`() {
        listOf(
            "/manga/some-title-slug-12345.html",
            "/manga/12345.html",
            "/galleries/12345.html",
            "https://hitomi.la/galleries/12345.html",
            "https://www.hitomi.la/manga/some-title-slug-12345.html?utm=1#top",
            "https://hitomi.la/galleries/12345.html/",
            "/manga/another-slug-12345.html?x=1",
            "/manga/foo.bar-12345.html",
            "/manga/v1.2.foo.bar-12345.HTML",
            "https://hitomi.la/manga/v1.2.slug-12345.html?x=1#top",
        ).forEach { url ->
            HitomiSearchMetadata.hlIdFromUrl(url) shouldBe "12345"
            HitomiSearchMetadata.canonicalUrl(url) shouldBe canonical
        }
    }

    @Test
    fun `malformed or empty urls have no id and are left untouched`() {
        listOf(
            "",
            "/",
            "/manga/",
            "/manga/not-a-number.html",
            "https://hitomi.la/",
            "not a url at all",
        ).forEach { url ->
            HitomiSearchMetadata.hlIdFromUrl(url) shouldBe null
            HitomiSearchMetadata.canonicalUrl(url) shouldBe url
        }
    }

    @Test
    fun `non-hitomi urls are left untouched`() {
        val other = "https://example.com/galleries/12345.html"
        HitomiSearchMetadata.canonicalUrlOrNull(other) shouldBe null
        HitomiSearchMetadata.canonicalUrl(other) shouldBe other
    }

    @Test
    fun `createMangaInfo stores the canonical gallery url when the gallery id is known`() {
        val metadata = HitomiSearchMetadata().apply {
            hlId = "12345"
            title = "Gallery"
        }

        val manga = metadata.createMangaInfo(
            SManga.create().apply {
                url = "/manga/some-title-slug-12345.html"
                title = "Old title"
            },
        )

        manga.url shouldBe canonical
    }

    @Test
    fun `createMangaInfo keeps the incoming url when the gallery id is unknown`() {
        val metadata = HitomiSearchMetadata().apply {
            title = "Gallery"
        }

        val manga = metadata.createMangaInfo(
            SManga.create().apply {
                url = "/manga/not-a-number.html"
                title = "Old title"
            },
        )

        manga.url shouldBe "/manga/not-a-number.html"
    }
}
