package eu.kanade.tachiyomi.ui.browse.source.browse

import eu.kanade.domain.manga.interactor.DuplicateCheck
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaWithChapterCount

// KNS -->
class SingleMangaDuplicateCheckTest {
    @Test
    fun `only a complete check with no matches permits an automatic add`() {
        val manga = mockk<Manga>()
        val complete = DuplicateCheck(manga, null, emptyList())
        (null as DuplicateCheck?).canAddWithoutConfirmation() shouldBe false
        complete.copy(complete = false).canAddWithoutConfirmation() shouldBe false
        complete.copy(duplicates = listOf(mockk<MangaWithChapterCount>())).canAddWithoutConfirmation() shouldBe false
        complete.canAddWithoutConfirmation() shouldBe true
    }
}
// KNS <--
