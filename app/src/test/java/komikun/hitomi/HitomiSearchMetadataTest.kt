package komikun.hitomi

import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import exh.metadata.metadata.HitomiSearchMetadata
import exh.metadata.metadata.RaisedSearchMetadata
import exh.metadata.metadata.base.RaisedTag
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Test

/**
 * `createMangaInfo` builds the manga saved by the remote update path. It must carry the incoming
 * `SManga`'s full metadata forward and only override the Hitomi-derived fields.
 */
class HitomiSearchMetadataTest {

    @Test
    fun `createMangaInfo preserves every smanga field and applies hitomi overrides`() {
        val incomingMemo = buildJsonObject { put("mihon.test", "keep") }
        val incoming = SManga.create().apply {
            url = "/manga/some-title-slug-12345.html"
            title = "Incoming title"
            altTitles = listOf("Alt title")
            thumbnail_url = "https://incoming/cover.jpg"
            banner = "https://incoming/banner.jpg"
            artist = "Incoming artist"
            author = "Incoming author"
            status = SManga.ONGOING
            language = "en"
            originalLanguage = "ja"
            contentRating = SManga.ContentRating.Mature
            rating = SManga.Rating(score = 87, votes = 42)
            description = "Incoming description"
            genres = listOf("Original genre")
            externalLinks = listOf(
                SManga.ExternalLink(label = "Official", url = "https://official.example", language = "en"),
            )
            extraInfo = listOf(SManga.ExtraInfo(label = "Pages", value = "20"))
            trackers = mapOf(SManga.Tracker.AniList to "anilist-1")
            stats = SManga.Stats(views = 100, likes = 20, followers = 5)
            readingMode = SManga.ReadingMode.LongStrip
            update_strategy = UpdateStrategy.ALWAYS_UPDATE
            initialized = true
            this.memo = incomingMemo
        }
        val metadata = HitomiSearchMetadata().apply {
            hlId = "12345"
            title = "Gallery title"
            thumbnailUrl = "https://hitomi/cover.jpg"
            artists = listOf("Alice", "Bob")
            tags += RaisedTag(null, "Action", HitomiSearchMetadata.TAG_TYPE_DEFAULT)
            tags += RaisedTag(null, "Drama", HitomiSearchMetadata.TAG_TYPE_DEFAULT)
            tags += RaisedTag(null, "Hidden", RaisedSearchMetadata.TAG_TYPE_VIRTUAL)
        }

        val result = metadata.createMangaInfo(incoming)

        result.url shouldBe "https://hitomi.la/galleries/12345.html"
        result.title shouldBe "Gallery title"
        result.thumbnail_url shouldBe "https://hitomi/cover.jpg"
        result.artist shouldBe "Alice, Bob"
        result.genres shouldBe listOf("Action", "Drama")
        result.status shouldBe SManga.COMPLETED
        result.description shouldBe ""
        result.update_strategy shouldBe UpdateStrategy.ONLY_FETCH_ONCE

        result.altTitles shouldBe listOf("Alt title")
        result.banner shouldBe "https://incoming/banner.jpg"
        result.author shouldBe "Incoming author"
        result.language shouldBe "en"
        result.originalLanguage shouldBe "ja"
        result.contentRating shouldBe SManga.ContentRating.Mature
        result.rating?.score shouldBe 87
        result.rating?.votes shouldBe 42
        result.externalLinks.size shouldBe 1
        result.externalLinks.single().label shouldBe "Official"
        result.externalLinks.single().url shouldBe "https://official.example"
        result.externalLinks.single().language shouldBe "en"
        result.extraInfo.size shouldBe 1
        result.extraInfo.single().label shouldBe "Pages"
        result.extraInfo.single().value shouldBe "20"
        result.trackers shouldBe mapOf(SManga.Tracker.AniList to "anilist-1")
        result.stats shouldBe SManga.Stats(views = 100, likes = 20, followers = 5)
        result.readingMode shouldBe SManga.ReadingMode.LongStrip
        result.initialized shouldBe true
        result.memo shouldBe incomingMemo
    }

    @Test
    fun `createMangaInfo falls back to the incoming values when hitomi metadata lacks them`() {
        val incoming = SManga.create().apply {
            url = "/manga/not-a-number.html"
            title = "Incoming title"
            thumbnail_url = "https://incoming/cover.jpg"
            artist = "Incoming artist"
            author = "Incoming author"
            altTitles = listOf("Alt title")
            banner = "https://incoming/banner.jpg"
            language = "en"
            originalLanguage = "ja"
            contentRating = SManga.ContentRating.Teen
            rating = SManga.Rating(score = 50, votes = 3)
            genres = listOf("Original genre")
            readingMode = SManga.ReadingMode.RightToLeft
            initialized = true
        }

        val result = HitomiSearchMetadata().createMangaInfo(incoming)

        result.url shouldBe "/manga/not-a-number.html"
        result.title shouldBe "Incoming title"
        result.thumbnail_url shouldBe "https://incoming/cover.jpg"
        result.artist shouldBe ""
        result.genres shouldBe emptyList()
        result.status shouldBe SManga.COMPLETED
        result.description shouldBe ""
        result.update_strategy shouldBe UpdateStrategy.ONLY_FETCH_ONCE

        result.altTitles shouldBe listOf("Alt title")
        result.banner shouldBe "https://incoming/banner.jpg"
        result.author shouldBe "Incoming author"
        result.language shouldBe "en"
        result.originalLanguage shouldBe "ja"
        result.contentRating shouldBe SManga.ContentRating.Teen
        result.rating?.score shouldBe 50
        result.rating?.votes shouldBe 3
        result.readingMode shouldBe SManga.ReadingMode.RightToLeft
        result.initialized shouldBe true
    }
}
