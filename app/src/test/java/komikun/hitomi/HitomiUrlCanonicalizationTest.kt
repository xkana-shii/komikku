package komikun.hitomi

import eu.kanade.tachiyomi.source.model.SManga
import exh.metadata.metadata.HitomiSearchMetadata
import exh.source.HITOMI_OLD_ID
import io.kotest.matchers.shouldBe
import komikun.hitomi.HitomiIdentity
import komikun.hitomi.HitomiUrl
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
    fun `every real hitomi gallery type path canonicalises to the same gallery url`() {
        listOf(
            "/doujinshi/some-title-slug-12345.html",
            "/imageset/some-title-slug-12345.html",
            "/cg/some-title-slug-12345.html",
            "/artistcg/some-title-slug-12345.html",
            "/gamecg/some-title-slug-12345.html",
            "/cosplay/some-title-slug-12345.html",
            "/manga/some-title-slug-12345.html",
            "/galleries/some-title-slug-12345.html",
            "/reader/some-title-slug-12345.html",
            "doujinshi/some-title-slug-12345.html",
            "https://hitomi.la/doujinshi/some-title-slug-12345.html",
            "https://www.hitomi.la/imageset/some-title-slug-12345.html?x=1#y",
            "HTTPS://WWW.HITOMI.LA/gamecg/some-title-slug-12345.HTML/",
            "/cosplay/12345.html",
            "/reader/12345.html?utm=1",
            "/cg/foo-bar-baz-12345.html",
            "/artistcg/v1.2.slug-12345.HTML",
        ).forEach { url ->
            HitomiSearchMetadata.hlIdFromUrl(url) shouldBe "12345"
            HitomiSearchMetadata.canonicalUrlOrNull(url) shouldBe canonical
            HitomiSearchMetadata.canonicalUrl(url) shouldBe canonical
            HitomiUrl.hlIdFromUrl(url) shouldBe "12345"
            HitomiUrl.canonicalUrl(url) shouldBe canonical
            HitomiUrl.delegateGalleryUrl(url) shouldBe "/manga/gallery-12345.html"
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
            "https://hitomi.la/galleries/12345.htm",
            "/manga/-.html",
            "/manga/12345abc.html",
        ).forEach { url ->
            HitomiSearchMetadata.hlIdFromUrl(url) shouldBe null
            HitomiSearchMetadata.canonicalUrl(url) shouldBe url
            HitomiUrl.hlIdFromUrl(url) shouldBe null
            HitomiUrl.canonicalUrlOrNull(url) shouldBe null
            HitomiUrl.canonicalUrl(url) shouldBe url
            HitomiUrl.delegateGalleryUrl(url) shouldBe null
        }
    }

    @Test
    fun `non-hitomi hosts and non-gallery paths are rejected`() {
        listOf(
            "https://example.com/galleries/12345.html",
            "https://hitomi.la.evil.com/galleries/12345.html",
            "https://not-hitomi.la/reader/12345.html",
            "https://hitomi.la/",
            "https://hitomi.la/foo/12345.html",
            "/foo/12345.html",
            "/12345.html",
            "https://hitomi.la/12345.html",
        ).forEach { url ->
            HitomiSearchMetadata.canonicalUrlOrNull(url) shouldBe null
            HitomiSearchMetadata.canonicalUrl(url) shouldBe url
            HitomiUrl.canonicalUrlOrNull(url) shouldBe null
            HitomiUrl.canonicalUrl(url) shouldBe url
        }
    }

    @Test
    fun `non-hitomi urls are left untouched`() {
        val other = "https://example.com/galleries/12345.html"
        HitomiSearchMetadata.canonicalUrlOrNull(other) shouldBe null
        HitomiSearchMetadata.canonicalUrl(other) shouldBe other
    }

    @Test
    fun `hitomi source ids share one identity family including the old in-app id`() {
        HitomiIdentity.SOURCE_IDS.size shouldBe 26
        HitomiIdentity.SOURCE_IDS.distinct().size shouldBe 26
        HitomiIdentity.SOURCE_IDS.first() shouldBe 690123758188633713L
        HitomiIdentity.SOURCE_IDS.last() shouldBe 7152495211541141858L
        HitomiIdentity.OLD_SOURCE_ID shouldBe 6910L
        HITOMI_OLD_ID shouldBe HitomiIdentity.OLD_SOURCE_ID
        HitomiIdentity.FAMILY_SOURCE_IDS shouldBe HitomiIdentity.SOURCE_IDS
        HitomiIdentity.CANONICAL_SOURCE_IDS shouldBe HitomiIdentity.SOURCE_IDS + 6910L

        HitomiIdentity.isHitomiSourceId(HitomiIdentity.SOURCE_IDS.first()) shouldBe true
        HitomiIdentity.isHitomiFamilySourceId(HitomiIdentity.SOURCE_IDS.first()) shouldBe true
        HitomiIdentity.isHitomiSourceId(HitomiIdentity.OLD_SOURCE_ID) shouldBe true
        HitomiIdentity.isHitomiFamilySourceId(HitomiIdentity.OLD_SOURCE_ID) shouldBe false
        HitomiIdentity.isHitomiSourceId(123L) shouldBe false
        HitomiIdentity.isHitomiFamilySourceId(123L) shouldBe false

        HitomiIdentity.delegatedSourceId(HitomiIdentity.OLD_SOURCE_ID) shouldBe
            HitomiIdentity.SOURCE_IDS.first()
        HitomiIdentity.normalizeSourceId(HitomiIdentity.OLD_SOURCE_ID) shouldBe
            HitomiIdentity.SOURCE_IDS.first()
        HitomiIdentity.normalizeSourceId(HitomiIdentity.SOURCE_IDS.last()) shouldBe
            HitomiIdentity.SOURCE_IDS.last()

        HitomiIdentity.normalizeIdentity(
            HitomiIdentity.OLD_SOURCE_ID,
            "/doujinshi/some-slug-12345.html",
        ) shouldBe (HitomiIdentity.SOURCE_IDS.first() to canonical)
        HitomiIdentity.normalizeIdentity(
            HitomiIdentity.SOURCE_IDS.last(),
            "https://www.hitomi.la/cg/some-slug-12345.html?x=1#f",
        ) shouldBe (HitomiIdentity.SOURCE_IDS.last() to canonical)
        HitomiIdentity.normalizeIdentity(123L, "/doujinshi/some-slug-12345.html") shouldBe
            (123L to "/doujinshi/some-slug-12345.html")
    }

    @Test
    fun `source aware canonicalisation and delegation apply only to hitomi ids`() {
        val relative = "/imageset/some-slug-12345.html"

        HitomiUrl.canonicalizeUrlForSource(HitomiIdentity.SOURCE_IDS.first(), relative) shouldBe canonical
        HitomiUrl.canonicalizeUrlForSource(HitomiIdentity.OLD_SOURCE_ID, relative) shouldBe canonical
        HitomiUrl.canonicalizeUrlForSource(123L, relative) shouldBe relative
        HitomiUrl.canonicalizeUrlForSource(HitomiIdentity.SOURCE_IDS.first(), "not a url") shouldBe "not a url"

        HitomiUrl.canonicalizeUrlForSources(
            setOf(123L, HitomiIdentity.SOURCE_IDS.last()),
            relative,
        ) shouldBe canonical
        HitomiUrl.canonicalizeUrlForSources(
            listOf(123L, 456L),
            relative,
        ) shouldBe relative

        HitomiUrl.delegateGalleryUrlForSource(
            HitomiIdentity.SOURCE_IDS.first(),
            relative,
        ) shouldBe "/manga/gallery-12345.html"
        HitomiUrl.delegateGalleryUrlForSource(
            HitomiIdentity.OLD_SOURCE_ID,
            relative,
        ) shouldBe "/manga/gallery-12345.html"
        HitomiUrl.delegateGalleryUrlForSource(123L, relative) shouldBe null
        HitomiUrl.delegateGalleryUrlForSource(HitomiIdentity.SOURCE_IDS.first(), "not a url") shouldBe null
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
