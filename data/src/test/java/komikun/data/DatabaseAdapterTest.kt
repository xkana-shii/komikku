package komikun.data

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Test
import tachiyomi.data.ChapterStatsColumnAdapter
import tachiyomi.data.ChapterThumbnailColumnAdapter
import tachiyomi.data.ExternalLinksColumnAdapter
import tachiyomi.data.ExtraInfoColumnAdapter
import tachiyomi.data.MangaRatingColumnAdapter
import tachiyomi.data.MangaStatsColumnAdapter
import tachiyomi.data.MangaTrackersColumnAdapter
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.StringListColumnAdapter
import tachiyomi.domain.chapter.model.ChapterStats
import tachiyomi.domain.chapter.model.ChapterThumbnail
import tachiyomi.domain.manga.model.ExternalLink
import tachiyomi.domain.manga.model.ExtraInfo
import tachiyomi.domain.manga.model.MangaRating
import tachiyomi.domain.manga.model.MangaStats
import tachiyomi.domain.manga.model.MangaTracker

class DatabaseAdapterTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `string list adapter fast paths empty payloads and preserves non-empty and malformed behavior`() {
        StringListColumnAdapter.decode("") shouldBe emptyList()
        StringListColumnAdapter.decode("[]") shouldBe emptyList()
        StringListColumnAdapter.decode("[]") shouldBe json.decodeFromString<List<String>>("[]")

        val payload = """["one","two"]"""
        val expected = json.decodeFromString<List<String>>(payload)
        expected shouldBe listOf("one", "two")
        StringListColumnAdapter.decode(payload) shouldBe expected

        shouldThrow<SerializationException> { StringListColumnAdapter.decode(" ") }
        shouldThrow<SerializationException> { StringListColumnAdapter.decode("[") }
    }

    @Test
    fun `external links and extra info fast path empty arrays and preserve other payloads`() {
        ExternalLinksColumnAdapter.decode("[]") shouldBe emptyList()
        ExternalLinksColumnAdapter.decode("[]") shouldBe
            json.decodeFromString<List<ExternalLink>>("[]")
        val links = """[{"label":"Source","url":"https://example.test","language":"en"}]"""
        val expectedLinks = json.decodeFromString<List<ExternalLink>>(links)
        expectedLinks shouldBe listOf(ExternalLink("Source", "https://example.test", "en"))
        ExternalLinksColumnAdapter.decode(links) shouldBe expectedLinks
        shouldThrow<SerializationException> { ExternalLinksColumnAdapter.decode(" ") }

        ExtraInfoColumnAdapter.decode("[]") shouldBe emptyList()
        ExtraInfoColumnAdapter.decode("[]") shouldBe json.decodeFromString<List<ExtraInfo>>("[]")
        val info = """[{"label":"Author","value":"Someone"}]"""
        val expectedInfo = json.decodeFromString<List<ExtraInfo>>(info)
        expectedInfo shouldBe listOf(ExtraInfo("Author", "Someone"))
        ExtraInfoColumnAdapter.decode(info) shouldBe expectedInfo
        shouldThrow<SerializationException> { ExtraInfoColumnAdapter.decode(" ") }
    }

    @Test
    fun `manga trackers adapter fast paths the empty object and keeps key mapping`() {
        MangaTrackersColumnAdapter.decode("{}") shouldBe emptyMap()
        MangaTrackersColumnAdapter.decode("{}") shouldBe emptyMap<MangaTracker, String>()

        val payload = """{"anilist":"123","unknown":"456"}"""
        MangaTrackersColumnAdapter.decode(payload) shouldBe mapOf(MangaTracker.AniList to "123")

        shouldThrow<SerializationException> { MangaTrackersColumnAdapter.decode("{") }
    }

    @Test
    fun `manga and chapter stats adapters fast path the empty object and preserve explicit values`() {
        MangaStatsColumnAdapter.decode("{}") shouldBe MangaStats()
        MangaStatsColumnAdapter.decode("{}") shouldBe json.decodeFromString<MangaStats>("{}")
        val mangaStats = """{"views":10,"likes":20,"followers":30}"""
        val expectedMangaStats = json.decodeFromString<MangaStats>(mangaStats)
        expectedMangaStats shouldBe MangaStats(views = 10, likes = 20, followers = 30)
        MangaStatsColumnAdapter.decode(mangaStats) shouldBe expectedMangaStats
        shouldThrow<SerializationException> { MangaStatsColumnAdapter.decode("{") }

        ChapterStatsColumnAdapter.decode("{}") shouldBe ChapterStats()
        ChapterStatsColumnAdapter.decode("{}") shouldBe json.decodeFromString<ChapterStats>("{}")
        val chapterStats = """{"views":3,"likes":4}"""
        val expectedChapterStats = json.decodeFromString<ChapterStats>(chapterStats)
        expectedChapterStats shouldBe ChapterStats(views = 3, likes = 4)
        ChapterStatsColumnAdapter.decode(chapterStats) shouldBe expectedChapterStats
        shouldThrow<SerializationException> { ChapterStatsColumnAdapter.decode("{") }
    }

    @Test
    fun `manga rating and chapter thumbnail have no empty fast path and keep decoding values`() {
        val rating = """{"score":80,"votes":4}"""
        val expectedRating = json.decodeFromString<MangaRating>(rating)
        expectedRating shouldBe MangaRating(score = 80, votes = 4)
        MangaRatingColumnAdapter.decode(rating) shouldBe expectedRating
        shouldThrow<SerializationException> { MangaRatingColumnAdapter.decode("{}") }

        val thumbnail = """{"url":"https://example.test/thumb.jpg","aspectRatio":1.5}"""
        val expectedThumbnail = json.decodeFromString<ChapterThumbnail>(thumbnail)
        expectedThumbnail shouldBe ChapterThumbnail("https://example.test/thumb.jpg", 1.5)
        ChapterThumbnailColumnAdapter.decode(thumbnail) shouldBe expectedThumbnail
        shouldThrow<SerializationException> { ChapterThumbnailColumnAdapter.decode("{}") }
    }

    @Test
    fun `memo adapter fast paths empty object bytes and preserves non-empty and malformed payloads`() {
        val emptyBytes = "{}".encodeToByteArray()
        MemoColumnAdapter.decode(emptyBytes) shouldBe JsonObject(emptyMap())
        MemoColumnAdapter.decode(emptyBytes) shouldBe json.decodeFromString<JsonObject>("{}")

        val payload = """{"key":"value"}"""
        val expected = json.decodeFromString<JsonObject>(payload)
        MemoColumnAdapter.decode(payload.encodeToByteArray()) shouldBe expected

        shouldThrow<SerializationException> { MemoColumnAdapter.decode(ByteArray(0)) }
        shouldThrow<SerializationException> { MemoColumnAdapter.decode("{".encodeToByteArray()) }
    }
}
