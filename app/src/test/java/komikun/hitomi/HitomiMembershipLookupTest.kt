// KUN -->
package komikun.hitomi

import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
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
 * Browse/search/feed membership lookups use the Hitomi-family favourite query only for the
 * delegated Hitomi family; every other source (and the old in-app id) keeps the exact lookup, and
 * the exact `subscribe`/`await` interactor methods are never widened.
 */
class HitomiMembershipLookupTest {

    private val repository = mockk<MangaRepository>()
    private val getManga = GetManga(repository)
    private val manga = mockk<Manga>()
    private val enSource = HitomiIdentity.SOURCE_IDS[1]

    @Test
    fun `hitomi family subscription uses the family favorite lookup`() {
        every {
            repository.getMembershipMangaByUrlAndSourceIdsAsFlow("/manga/slug-1.html", HitomiIdentity.SOURCE_IDS, enSource)
        } returns flowOf(manga)

        runBlocking {
            getManga.subscribeForMembership("/manga/slug-1.html", enSource).first() shouldBe manga
        }

        verify(exactly = 1) {
            repository.getMembershipMangaByUrlAndSourceIdsAsFlow("/manga/slug-1.html", HitomiIdentity.SOURCE_IDS, enSource)
        }
        verify(exactly = 0) { repository.getMangaByUrlAndSourceIdAsFlow(any(), any()) }
    }

    @Test
    fun `hitomi family await uses the family favorite lookup`() {
        runBlocking {
            coEvery {
                repository.getMembershipMangaByUrlAndSourceIds("/manga/slug-2.html", HitomiIdentity.SOURCE_IDS, enSource)
            } returns manga

            getManga.awaitForMembership("/manga/slug-2.html", enSource) shouldBe manga

            coVerify(exactly = 1) {
                repository.getMembershipMangaByUrlAndSourceIds("/manga/slug-2.html", HitomiIdentity.SOURCE_IDS, enSource)
            }
            coVerify(exactly = 0) { repository.getMangaByUrlAndSourceId(any(), any()) }
        }
    }

    @Test
    fun `non hitomi and old source ids keep the exact lookup`() {
        every { repository.getMangaByUrlAndSourceIdAsFlow("/manga/slug-3.html", 100L) } returns flowOf(manga)
        every {
            repository.getMangaByUrlAndSourceIdAsFlow("/manga/slug-4.html", HitomiIdentity.OLD_SOURCE_ID)
        } returns flowOf(manga)
        runBlocking {
            getManga.subscribeForMembership("/manga/slug-3.html", 100L).first() shouldBe manga
            getManga.subscribeForMembership("/manga/slug-4.html", HitomiIdentity.OLD_SOURCE_ID).first() shouldBe manga
            coEvery { repository.getMangaByUrlAndSourceId("/manga/slug-5.html", 100L) } returns manga
            getManga.awaitForMembership("/manga/slug-5.html", 100L) shouldBe manga
        }

        verify(exactly = 1) { repository.getMangaByUrlAndSourceIdAsFlow("/manga/slug-3.html", 100L) }
        verify(exactly = 1) {
            repository.getMangaByUrlAndSourceIdAsFlow("/manga/slug-4.html", HitomiIdentity.OLD_SOURCE_ID)
        }
        verify(exactly = 0) { repository.getMembershipMangaByUrlAndSourceIdsAsFlow(any(), any(), any()) }
    }

    @Test
    fun `exact subscribe and await are not widened to the family`() {
        every { repository.getMangaByUrlAndSourceIdAsFlow("/manga/slug-6.html", enSource) } returns flowOf(manga)
        runBlocking {
            getManga.subscribe("/manga/slug-6.html", enSource).first() shouldBe manga
            coEvery { repository.getMangaByUrlAndSourceId("/manga/slug-7.html", enSource) } returns manga
            getManga.await("/manga/slug-7.html", enSource) shouldBe manga
        }

        verify(exactly = 1) { repository.getMangaByUrlAndSourceIdAsFlow("/manga/slug-6.html", enSource) }
        verify(exactly = 0) { repository.getMembershipMangaByUrlAndSourceIdsAsFlow(any(), any(), any()) }
    }
}
// KUN <--
