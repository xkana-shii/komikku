// SPDX-License-Identifier: Apache-2.0
package komikun.entryfixes

import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import mihon.domain.migration.usecases.MigrateMangaUseCase
import mihon.feature.migration.dialog.MigrateDialogViewModel
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.manga.model.Manga

class MigrateDialogViewModelTest {

    private val sourcePreferences = SourcePreferences(InMemoryPreferenceStore())
    private val coverCache = mockk<CoverCache>(relaxed = true)
    private val downloadManager = mockk<DownloadManager>(relaxed = true)
    private val migrateManga = mockk<MigrateMangaUseCase>(relaxed = true)

    private fun viewModel() = MigrateDialogViewModel(
        sourcePreference = sourcePreferences,
        coverCache = coverCache,
        downloadManager = downloadManager,
        migrateManga = migrateManga,
    )

    @Test
    fun `stale migrated state from another pair is not visible`() = runTest {
        val viewModel = viewModel()
        val currentA = manga(1L)
        val targetA = manga(2L)
        val currentB = manga(3L)
        val targetB = manga(4L)

        viewModel.init(currentA, targetA)
        viewModel.migrateManga(currentA, targetA, replace = true) shouldBe true
        viewModel.state.value.isMigrated shouldBe true

        viewModel.state.value.visibleFor(currentB, targetB) shouldBe null
        viewModel.state.value.visibleFor(currentA, targetA) shouldBe viewModel.state.value
    }

    @Test
    fun `migrateManga refuses a request whose pair does not match the held state`() = runTest {
        val viewModel = viewModel()
        val currentA = manga(1L)
        val targetA = manga(2L)
        val currentB = manga(3L)
        val targetB = manga(4L)

        viewModel.init(currentA, targetA)
        val selectedA = viewModel.state.value.selectedFlags

        viewModel.migrateManga(currentB, targetB, replace = true) shouldBe false

        coVerify(exactly = 0) { migrateManga.invoke(any(), any(), any(), any(), any()) }
        viewModel.state.value.current?.id shouldBe currentA.id
        viewModel.state.value.target?.id shouldBe targetA.id
        viewModel.state.value.selectedFlags shouldBe selectedA
        viewModel.state.value.isMigrated shouldBe false
        viewModel.state.value.visibleFor(currentB, targetB) shouldBe null
    }

    @Test
    fun `a failed migration resets state and reports incomplete so the dialog stays open`() = runTest {
        val viewModel = viewModel()
        val current = manga(1L)
        val target = manga(2L)
        coEvery { migrateManga.invoke(any(), any(), any(), any(), any()) } throws IllegalStateException("boom")

        viewModel.init(current, target)
        viewModel.migrateManga(current, target, replace = true) shouldBe false

        viewModel.state.value.matches(current, target) shouldBe true
        viewModel.state.value.isMigrating shouldBe false
        viewModel.state.value.isMigrated shouldBe false
    }

    @Test
    fun `init resets migrated state and flags for a new pair`() = runTest {
        val viewModel = viewModel()
        val currentA = manga(1L)
        val targetA = manga(2L)
        val currentB = manga(3L)
        val targetB = manga(4L)

        viewModel.init(currentA, targetA)
        viewModel.toggleSelection(mihon.domain.migration.models.MigrationFlag.NOTES)
        viewModel.migrateManga(currentA, targetA, replace = true) shouldBe true
        viewModel.state.value.isMigrated shouldBe true

        viewModel.init(currentB, targetB)

        viewModel.state.value.matches(currentB, targetB) shouldBe true
        viewModel.state.value.isMigrated shouldBe false
        viewModel.state.value.visibleFor(currentA, targetA) shouldBe null
    }

    private fun manga(id: Long) = Manga.create().copy(
        id = id,
        source = 1L,
        url = "/manga/$id",
        ogTitle = "Manga $id",
        favorite = true,
    )
}
