// SPDX-License-Identifier: Apache-2.0
package komikun.hitomi

import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import eu.kanade.tachiyomi.source.online.HttpSource
import exh.pref.DelegateSourcePreferences
import exh.source.EnhancedHttpSource
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Request
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar

private typealias PushRelated = suspend (relatedManga: Pair<String, List<SManga>>, completed: Boolean) -> Unit

/**
 * The delegate seam has to keep the Hitomi extension's accepted gallery-url form on the way in and
 * the canonical gallery url on the way out, whether `EnhancedHttpSource` is talking to the Hitomi
 * wrapper (delegate on) or straight to the raw extension (delegate off). Chapter/page/image urls
 * must pass through untouched.
 */
class EnhancedHttpSourceHitomiTest {

    private val hitomiId = HitomiIdentity.SOURCE_IDS.first()
    private var previousInjekt: InjektScope? = null

    @AfterEach
    fun tearDown() {
        previousInjekt?.let { Injekt = it }
        previousInjekt = null
    }

    private fun installDelegatePreference(enabled: Boolean): DelegateSourcePreferences {
        previousInjekt = Injekt
        val preferences = DelegateSourcePreferences(InMemoryPreferenceStore()).apply {
            delegateSources.set(enabled)
        }
        Injekt = InjektScope(DefaultRegistrar()).apply { addSingleton(preferences) }
        return preferences
    }

    private fun manga(url: String, title: String = "Gallery") = SManga.create().apply {
        this.url = url
        this.title = title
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

    private fun fakeHitomiSource(
        id: Long = hitomiId,
        block: HttpSource.() -> Unit = {},
    ): HttpSource = mockk<HttpSource>(relaxed = true).also { source ->
        every { source.id } returns id
        source.block()
    }

    @Test
    fun `delegate off canonicalises listing pages from the raw extension`(): Unit = runBlocking {
        installDelegatePreference(enabled = false)
        val original = fakeHitomiSource {
            coEvery { getPopularManga(1) } returns MangasPage(
                listOf(manga("/doujinshi/slug-123.html"), manga("/cosplay/slug-456.html")),
                hasNextPage = true,
            )
            coEvery { getSearchManga(1, "q", any()) } returns MangasPage(
                listOf(manga("https://www.hitomi.la/imageset/slug-789.html?x=1#f")),
                hasNextPage = false,
            )
            coEvery { getLatestUpdates(1) } returns MangasPage(
                listOf(manga("/reader/321.html")),
                hasNextPage = false,
            )
        }
        val enhanced = EnhancedHttpSource(original, fakeHitomiSource())

        enhanced.getPopularManga(1).mangas.map { it.url } shouldBe listOf(
            "https://hitomi.la/galleries/123.html",
            "https://hitomi.la/galleries/456.html",
        )
        enhanced.getSearchManga(1, "q", FilterList()).mangas.single().url shouldBe
            "https://hitomi.la/galleries/789.html"
        enhanced.getLatestUpdates(1).mangas.single().url shouldBe
            "https://hitomi.la/galleries/321.html"
    }

    @Test
    fun `delegate off translates gallery inputs and canonicalises details update related and manga url`(): Unit = runBlocking {
        installDelegatePreference(enabled = false)
        var updateInputUrl: String? = null
        var detailsRequestInputUrl: String? = null
        var mangaUrlInputUrl: String? = null
        var relatedInputUrl: String? = null
        var relatedInvoked = false
        val original = fakeHitomiSource {
            coEvery { getMangaUpdate(any(), any(), false, true) } answers {
                val input = firstArg<SManga>()
                updateInputUrl = input.url
                SMangaUpdate(
                    { manga("/doujinshi/slug-123.html", "Details") },
                    { emptyList() },
                    {
                        relatedInvoked = true
                        listOf(manga("/gamecg/related-456.html"))
                    },
                )
            }
            every { mangaDetailsRequest(any()) } answers {
                detailsRequestInputUrl = firstArg<SManga>().url
                Request.Builder().url("https://hitomi.la/manga/gallery-123.html").build()
            }
            every { getMangaUrl(any()) } answers {
                mangaUrlInputUrl = firstArg<SManga>().url
                "https://hitomi.la" + firstArg<SManga>().url
            }
            coEvery { fetchRelatedMangaList(any()) } answers {
                relatedInputUrl = firstArg<SManga>().url
                listOf(manga("/artistcg/related-789.html"))
            }
        }
        val enhanced = EnhancedHttpSource(original, fakeHitomiSource())

        val update = enhanced.getMangaUpdate(
            manga("https://hitomi.la/galleries/123.html"),
            emptyList(),
            fetchDetails = false,
            fetchChapters = true,
        )
        updateInputUrl shouldBe "/manga/gallery-123.html"
        update.manga().url shouldBe "https://hitomi.la/galleries/123.html"
        relatedInvoked shouldBe false
        update.related!!().single().url shouldBe "https://hitomi.la/galleries/456.html"
        relatedInvoked shouldBe true

        enhanced.mangaDetailsRequest(manga("https://hitomi.la/galleries/123.html"))
        detailsRequestInputUrl shouldBe "/manga/gallery-123.html"

        enhanced.getMangaUrl(manga("/doujinshi/slug-123.html")) shouldBe
            "https://hitomi.la/galleries/123.html"
        mangaUrlInputUrl shouldBe "/manga/gallery-123.html"

        enhanced.fetchRelatedMangaList(manga("https://hitomi.la/galleries/123.html"))
            .single().url shouldBe "https://hitomi.la/galleries/789.html"
        relatedInputUrl shouldBe "/manga/gallery-123.html"
    }

    @Test
    fun `delegate on translates and canonicalises through the enhanced source`(): Unit = runBlocking {
        installDelegatePreference(enabled = true)
        var updateInputUrl: String? = null
        var relatedInputUrl: String? = null
        val enhancedSource = fakeHitomiSource {
            coEvery { getPopularManga(1) } returns MangasPage(
                listOf(manga("/doujinshi/slug-123.html")),
                hasNextPage = false,
            )
            coEvery { getMangaUpdate(any(), any(), false, true) } answers {
                val input = firstArg<SManga>()
                updateInputUrl = input.url
                SMangaUpdate(
                    { manga("/manga/slug-123.html", "Details") },
                    { emptyList() },
                    { listOf(manga("/cosplay/related-456.html")) },
                )
            }
            coEvery { fetchRelatedMangaList(any()) } answers {
                relatedInputUrl = firstArg<SManga>().url
                listOf(manga("/imageset/related-789.html"))
            }
        }
        val enhanced = EnhancedHttpSource(fakeHitomiSource(), enhancedSource)

        enhanced.getPopularManga(1).mangas.single().url shouldBe
            "https://hitomi.la/galleries/123.html"

        val update = enhanced.getMangaUpdate(
            manga("https://hitomi.la/galleries/123.html"),
            emptyList(),
            fetchDetails = false,
            fetchChapters = true,
        )
        updateInputUrl shouldBe "/manga/gallery-123.html"
        update.manga().url shouldBe "https://hitomi.la/galleries/123.html"
        update.related!!().single().url shouldBe "https://hitomi.la/galleries/456.html"

        enhanced.fetchRelatedMangaList(manga("https://hitomi.la/galleries/123.html"))
            .single().url shouldBe "https://hitomi.la/galleries/789.html"
        relatedInputUrl shouldBe "/manga/gallery-123.html"
    }

    @Test
    fun `delegate off canonicalises related push results and translates their input`(): Unit = runBlocking {
        installDelegatePreference(enabled = false)
        var mangaForExtension: String? = null
        var extensionPush: PushRelated? = null
        var searchPush: PushRelated? = null
        var pushed: Pair<String, List<SManga>>? = null
        val original = fakeHitomiSource {
            coEvery { getRelatedMangaListByExtension(any(), any()) } answers {
                mangaForExtension = firstArg<SManga>().url
                extensionPush = secondArg<PushRelated>()
            }
            coEvery { getRelatedMangaListBySearch(any(), any()) } answers {
                searchPush = secondArg<PushRelated>()
            }
        }
        val enhanced = EnhancedHttpSource(original, fakeHitomiSource())

        enhanced.getRelatedMangaListByExtension(
            manga("https://hitomi.la/galleries/123.html"),
        ) { related, _ -> pushed = related }
        mangaForExtension shouldBe "/manga/gallery-123.html"
        extensionPush!!(Pair("keyword", listOf(manga("/cg/related-123.html"))), false)
        pushed!!.first shouldBe "keyword"
        pushed!!.second.single().url shouldBe "https://hitomi.la/galleries/123.html"

        pushed = null
        enhanced.getRelatedMangaListBySearch(
            manga("https://hitomi.la/galleries/123.html"),
        ) { related, _ -> pushed = related }
        searchPush!!(Pair("keyword", listOf(manga("/manga/related-456.html"))), false)
        pushed!!.second.single().url shouldBe "https://hitomi.la/galleries/456.html"
    }

    @Test
    fun `delegate off leaves chapter and page urls untouched`(): Unit = runBlocking {
        installDelegatePreference(enabled = false)
        var chapterUrl: String? = null
        var imageUrl: String? = null
        val original = fakeHitomiSource {
            coEvery { getPageList(any()) } answers {
                chapterUrl = firstArg<SChapter>().url
                listOf(Page("/images/1.jpg", "https://hitomi.la/images/1.jpg"))
            }
            every { getChapterUrl(any()) } answers {
                chapterUrl = firstArg<SChapter>().url
                "https://hitomi.la" + firstArg<SChapter>().url
            }
            coEvery { getImageUrl(any()) } answers {
                imageUrl = firstArg<Page>().url
                "https://hitomi.la/images/1.jpg"
            }
        }
        val enhanced = EnhancedHttpSource(original, fakeHitomiSource())
        val chapter = SChapter.create().apply { url = "/reader/999.html" }
        val page = Page("/images/1.jpg", "https://hitomi.la/images/1.jpg")

        enhanced.getPageList(chapter).single().url shouldBe "/images/1.jpg"
        chapterUrl shouldBe "/reader/999.html"

        enhanced.getChapterUrl(chapter) shouldBe "https://hitomi.la/reader/999.html"
        chapterUrl shouldBe "/reader/999.html"

        enhanced.getImageUrl(page) shouldBe "https://hitomi.la/images/1.jpg"
        imageUrl shouldBe "/images/1.jpg"
    }

    @Test
    fun `all smanga fields survive delegate translation and canonicalization in both delegate modes`(): Unit = runBlocking {
        listOf(false, true).forEach { delegateEnabled ->
            installDelegatePreference(enabled = delegateEnabled)
            var updateInput: SManga? = null
            val details = fullManga("/manga/gallery-124.html")
            val delegateSource = fakeHitomiSource {
                coEvery { getMangaUpdate(any(), any(), true, false) } answers {
                    updateInput = firstArg<SManga>()
                    SMangaUpdate({ details }, { emptyList() }, null)
                }
            }
            val enhanced = if (delegateEnabled) {
                EnhancedHttpSource(fakeHitomiSource(), delegateSource)
            } else {
                EnhancedHttpSource(delegateSource, fakeHitomiSource())
            }

            val update = enhanced.getMangaUpdate(
                fullManga("https://hitomi.la/galleries/124.html"),
                emptyList(),
                fetchDetails = true,
                fetchChapters = false,
            )

            val input = updateInput
            (input != null) shouldBe true
            input!!.shouldBeFullManga("/manga/gallery-124.html")
            update.manga().shouldBeFullManga("https://hitomi.la/galleries/124.html")
        }
    }

    @Test
    fun `both delegate modes translate details chapter list and new chapter inputs and leave chapter urls untouched`(): Unit =
        runBlocking {
            listOf(false, true).forEach { delegateEnabled ->
                installDelegatePreference(enabled = delegateEnabled)
                var detailsInput: String? = null
                var chapterListInput: String? = null
                var prepareInput: String? = null
                var chapterUrlSeen: String? = null
                val delegateSource = fakeHitomiSource {
                    every { mangaDetailsRequest(any()) } answers {
                        detailsInput = firstArg<SManga>().url
                        Request.Builder().url("https://hitomi.la/manga/gallery-123.html").build()
                    }
                    coEvery { getMangaUpdate(any(), any(), false, true) } answers {
                        val input = firstArg<SManga>()
                        chapterListInput = input.url
                        SMangaUpdate(
                            input,
                            { listOf(SChapter.create().apply { url = "/reader/999.html" }) },
                            null,
                        )
                    }
                    every { prepareNewChapter(any(), any()) } answers {
                        prepareInput = secondArg<SManga>().url
                    }
                    every { getChapterUrl(any()) } answers {
                        chapterUrlSeen = firstArg<SChapter>().url
                        "https://hitomi.la" + firstArg<SChapter>().url
                    }
                }
                val enhanced = if (delegateEnabled) {
                    EnhancedHttpSource(fakeHitomiSource(), delegateSource)
                } else {
                    EnhancedHttpSource(delegateSource, fakeHitomiSource())
                }
                val manga = fullManga("https://hitomi.la/galleries/123.html")
                enhanced.mangaDetailsRequest(manga)
                detailsInput shouldBe "/manga/gallery-123.html"

                val chapters = enhanced.fetchChapterList(manga).toBlocking().first()
                chapters.single().url shouldBe "/reader/999.html"
                chapterListInput shouldBe "/manga/gallery-123.html"

                val chapter = SChapter.create().apply { url = "/reader/999.html" }
                enhanced.prepareNewChapter(chapter, manga)
                prepareInput shouldBe "/manga/gallery-123.html"
                chapter.url shouldBe "/reader/999.html"

                enhanced.getChapterUrl(chapter) shouldBe "https://hitomi.la/reader/999.html"
                chapterUrlSeen shouldBe "/reader/999.html"
            }
        }

    @Test
    fun `non hitomi sources pass through untouched`(): Unit = runBlocking {
        installDelegatePreference(enabled = false)
        var inputUrl: String? = null
        val original = fakeHitomiSource(id = 123L) {
            coEvery { getPopularManga(1) } returns MangasPage(
                listOf(manga("/doujinshi/slug-123.html")),
                hasNextPage = false,
            )
            coEvery { getMangaUpdate(any(), any(), false, false) } answers {
                inputUrl = firstArg<SManga>().url
                SMangaUpdate(firstArg<SManga>(), { emptyList() }, null)
            }
        }
        val enhanced = EnhancedHttpSource(original, fakeHitomiSource(id = 123L))

        enhanced.getPopularManga(1).mangas.single().url shouldBe "/doujinshi/slug-123.html"
        val update = enhanced.getMangaUpdate(
            manga("/doujinshi/slug-123.html"),
            emptyList(),
            fetchDetails = false,
            fetchChapters = false,
        )
        inputUrl shouldBe "/doujinshi/slug-123.html"
        update.manga().url shouldBe "/doujinshi/slug-123.html"
    }
}
