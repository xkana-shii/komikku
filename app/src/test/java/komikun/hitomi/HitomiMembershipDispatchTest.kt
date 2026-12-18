// SPDX-License-Identifier: Apache-2.0
// KUN -->
package komikun.hitomi

import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository

/**
 * Membership lookups for the browse/feed/global-search/recommends UI surfaces go through
 * [GetManga.subscribeForMembership]: every one of the 26 delegated Hitomi language sources looks
 * up the user's favorite across the whole family, while non-Hitomi sources and the pre-delegation
 * in-app id keep the exact (url, source) lookup.
 */
class HitomiMembershipDispatchTest {

    private val canonicalUrl = "https://hitomi.la/galleries/12345.html"
    private val allSourceId = HitomiIdentity.SOURCE_IDS.first()
    private val enSourceId = HitomiIdentity.SOURCE_IDS[1]

    private fun favoriteRow(sourceId: Long, id: Long = 99L) = Manga.create().copy(
        id = id,
        source = sourceId,
        favorite = true,
        url = canonicalUrl,
    )

    private fun listingRow(sourceId: Long, id: Long = 100L) = Manga.create().copy(
        id = id,
        source = sourceId,
        favorite = false,
        url = canonicalUrl,
    )

    @Test
    fun `every hitomi family source id looks up a favorite across the family`() = runBlocking<Unit> {
        HitomiIdentity.SOURCE_IDS.size shouldBe 26
        HitomiIdentity.SOURCE_IDS.forEach { requestingSourceId ->
            // The favorite was filed under another language source; the lookup must still find it
            // and return that row without rewriting its source/url.
            val favorite = favoriteRow(sourceId = enSourceId)
            val repository = mockk<MangaRepository> {
                every {
                    getMembershipMangaByUrlAndSourceIdsAsFlow(
                        canonicalUrl,
                        HitomiIdentity.SOURCE_IDS,
                        requestingSourceId,
                    )
                } returns flowOf(favorite)
            }
            val getManga = GetManga(repository)

            val result = getManga.subscribeForMembership(canonicalUrl, requestingSourceId).first()

            result shouldBe favorite
            result?.favorite shouldBe true
            result?.source shouldBe enSourceId
            verify(exactly = 1) {
                repository.getMembershipMangaByUrlAndSourceIdsAsFlow(
                    canonicalUrl,
                    HitomiIdentity.SOURCE_IDS,
                    requestingSourceId,
                )
            }
            verify(exactly = 0) { repository.getMangaByUrlAndSourceIdAsFlow(any(), any()) }
        }
    }

    @Test
    fun `a listing under the all language finds the favorite filed under another language`() =
        runBlocking<Unit> {
            val favorite = favoriteRow(sourceId = enSourceId, id = 7L)
            val repository = mockk<MangaRepository> {
                every {
                    getMembershipMangaByUrlAndSourceIdsAsFlow(
                        canonicalUrl,
                        HitomiIdentity.SOURCE_IDS,
                        allSourceId,
                    )
                } returns flowOf(favorite)
            }
            val getManga = GetManga(repository)

            val result = getManga.subscribeForMembership(canonicalUrl, allSourceId).first()

            result?.id shouldBe 7L
            result?.source shouldBe enSourceId
            result?.favorite shouldBe true
        }

    @Test
    fun `family lookup with no favorite emits null so the caller keeps the listing row`() = runBlocking<Unit> {
        val repository = mockk<MangaRepository> {
            every {
                getMembershipMangaByUrlAndSourceIdsAsFlow(
                    canonicalUrl,
                    HitomiIdentity.SOURCE_IDS,
                    allSourceId,
                )
            } returns flowOf(null)
        }
        val getManga = GetManga(repository)

        getManga.subscribeForMembership(canonicalUrl, allSourceId).first() shouldBe null

        verify(exactly = 1) {
            repository.getMembershipMangaByUrlAndSourceIdsAsFlow(
                canonicalUrl,
                HitomiIdentity.SOURCE_IDS,
                allSourceId,
            )
        }
    }

    @Test
    fun `non-hitomi source keeps the exact url and source lookup`() = runBlocking<Unit> {
        val sourceId = 42L
        val exact = listingRow(sourceId)
        val repository = mockk<MangaRepository> {
            every { getMangaByUrlAndSourceIdAsFlow(canonicalUrl, sourceId) } returns flowOf(exact)
        }
        val getManga = GetManga(repository)

        getManga.subscribeForMembership(canonicalUrl, sourceId).first() shouldBe exact

        verify(exactly = 1) { repository.getMangaByUrlAndSourceIdAsFlow(canonicalUrl, sourceId) }
        verify(exactly = 0) {
            repository.getMembershipMangaByUrlAndSourceIdsAsFlow(any(), any(), any())
        }
    }

    @Test
    fun `old in-app hitomi id is not the delegated family and stays exact`() = runBlocking<Unit> {
        HitomiIdentity.isHitomiFamilySourceId(HitomiIdentity.OLD_SOURCE_ID) shouldBe false
        HitomiIdentity.SOURCE_IDS.contains(HitomiIdentity.OLD_SOURCE_ID) shouldBe false

        val exact = listingRow(HitomiIdentity.OLD_SOURCE_ID)
        val repository = mockk<MangaRepository> {
            every {
                getMangaByUrlAndSourceIdAsFlow(canonicalUrl, HitomiIdentity.OLD_SOURCE_ID)
            } returns flowOf(exact)
        }
        val getManga = GetManga(repository)

        getManga.subscribeForMembership(canonicalUrl, HitomiIdentity.OLD_SOURCE_ID).first() shouldBe exact

        verify(exactly = 1) {
            repository.getMangaByUrlAndSourceIdAsFlow(canonicalUrl, HitomiIdentity.OLD_SOURCE_ID)
        }
        verify(exactly = 0) {
            repository.getMembershipMangaByUrlAndSourceIdsAsFlow(any(), any(), any())
        }
    }
}
// KUN <--
