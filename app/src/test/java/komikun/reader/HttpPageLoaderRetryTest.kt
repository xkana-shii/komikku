package komikun.reader

import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.loader.retryNeedsQueue
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * `HttpPageLoader.retryPage` is Android-bound (its `ChapterCache` needs a `Context`, plus a real
 * `HttpSource`), so the decision it makes on a failed page is asserted through this pure seam.
 */
class HttpPageLoaderRetryTest {

    @Test
    fun `a page whose image failed to decode is queued for the retry`() {
        // The viewers show the error but leave the page Ready, so this is the whole fix.
        retryNeedsQueue(Page.State.Ready) shouldBe true
    }

    @Test
    fun `pages already queued or loading are not requeued`() {
        retryNeedsQueue(Page.State.Queue) shouldBe false
        retryNeedsQueue(Page.State.LoadPage) shouldBe false
        retryNeedsQueue(Page.State.DownloadImage) shouldBe false
    }

    @Test
    fun `a failed download is queued by the loader's own path, not this one`() {
        // retryPage already requeues Page.State.Error before this decision; keep that split.
        retryNeedsQueue(Page.State.Error(RuntimeException("boom"))) shouldBe false
    }
}
