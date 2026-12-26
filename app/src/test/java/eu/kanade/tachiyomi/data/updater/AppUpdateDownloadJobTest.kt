package eu.kanade.tachiyomi.data.updater

import android.app.Activity
import androidx.work.WorkInfo
import eu.kanade.tachiyomi.ui.base.place.OpenScreens
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test

class AppUpdateDownloadJobTest {

    private fun download(url: String, state: WorkInfo.State) = mockk<WorkInfo> {
        every { tags } returns setOf("AppUpdateDownload", "AppUpdateDownload:$url")
        every { this@mockk.state } returns state
    }

    @Test
    fun `a queued, running or blocked download of the URL is unfinished`() {
        for (state in listOf(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED)) {
            AppUpdateDownloadJob.hasUnfinishedDownload(listOf(download(URL, state)), URL) shouldBe true
        }
    }

    @Test
    fun `a finished download of the URL isn't unfinished`() {
        for (state in listOf(WorkInfo.State.SUCCEEDED, WorkInfo.State.FAILED, WorkInfo.State.CANCELLED)) {
            AppUpdateDownloadJob.hasUnfinishedDownload(listOf(download(URL, state)), URL) shouldBe false
        }
    }

    @Test
    fun `a download of another URL doesn't count`() {
        val infos = listOf(download(OTHER_URL, WorkInfo.State.RUNNING))

        AppUpdateDownloadJob.hasUnfinishedDownload(infos, URL) shouldBe false
    }

    @Test
    fun `no download at all doesn't count`() {
        AppUpdateDownloadJob.hasUnfinishedDownload(emptyList(), URL) shouldBe false
    }

    // KNS -->
    @Test
    fun `an automatic update waits while a screen is open`() {
        AppUpdateDownloadJob.shouldHoldInstall(scheduled = true, screensOpen = true) shouldBe true
        AppUpdateDownloadJob.shouldHoldInstall(scheduled = true, screensOpen = false) shouldBe false
    }

    @Test
    fun `an update the user started never waits`() {
        AppUpdateDownloadJob.shouldHoldInstall(scheduled = false, screensOpen = true) shouldBe false
    }

    @Test
    fun `screens count as open until the last one is closed`() {
        val main = mockk<Activity>()
        val reader = mockk<Activity>()
        OpenScreens.any shouldBe false
        OpenScreens.onActivityCreated(main, null)
        OpenScreens.onActivityCreated(reader, null)
        OpenScreens.onActivityDestroyed(reader)
        OpenScreens.any shouldBe true
        OpenScreens.onActivityDestroyed(main)
        OpenScreens.any shouldBe false
    }
    // KNS <--

    private companion object {
        const val URL = "https://example.org/v1.2.0/app.apk"
        const val OTHER_URL = "https://example.org/v1.3.0/app.apk"
    }
}
