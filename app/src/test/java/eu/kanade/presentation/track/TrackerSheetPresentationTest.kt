package eu.kanade.presentation.track

import eu.kanade.tachiyomi.data.track.EnhancedTracker
import eu.kanade.tachiyomi.data.track.Tracker
import eu.kanade.tachiyomi.ui.manga.track.TrackItem
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.datetime.LocalDate
import org.junit.jupiter.api.Test
import tachiyomi.domain.track.model.Track
import tachiyomi.domain.track.model.TrackDate
import tachiyomi.i18n.MR
import java.time.format.DateTimeFormatter
import kotlin.time.Instant

// KNS --> the unified tracker card restored from the previous personal fork
class TrackerSheetPresentationTest {

    private val format = DateTimeFormatter.ofPattern("dd.MM.yyyy")

    private fun tracker(id: Long, capable: Boolean = true, score: String = "0"): Tracker = mockk {
        every { this@mockk.id } returns id
        every { getStatus(any()) } returns null
        every { getScoreList() } returns if (capable) listOf("0", "1", "2") else emptyList()
        every { supportsReadingDates } returns capable
        every { supportsVolumes } returns false
        every { supportsFractionalVolumes } returns false
        every { supportsFractionalChapters } returns true
        every { displayScore(any()) } returns score
    }

    private fun item(
        id: Long,
        progress: Double = 3.0,
        total: Long = 100,
        score: Double = 0.0,
        capable: Boolean = true,
        displayScore: String = score.toString(),
    ) = TrackItem(
        Track(
            id = id,
            mangaId = 10,
            trackerId = id,
            remoteId = id,
            libraryId = null,
            title = "Title",
            lastReadVolume = 0.0,
            lastReadChapter = progress,
            totalVolumes = 0,
            totalChapters = total,
            status = 1,
            score = score,
            remoteUrl = "",
            startDate = TrackDate.Day(LocalDate(1970, 1, 2)),
            finishDate = null,
            private = false,
        ),
        tracker(id, capable, displayScore),
    )

    @Test
    fun `the card shows the preferred tracker and marks the trackers that differ from it`() {
        val one = item(1, capable = false)
        val two = item(2, progress = 8.0, score = 5.0)
        val first = TrackerSheetPresentation(listOf(one, two), 1, format, emptySet())
        first.primary shouldBe one
        first.preferredTrackerId shouldBe 1L
        first.supportsScore shouldBe false
        first.supportsReadingDates shouldBe false
        first.score shouldBe null
        first.startDate shouldBe null
        first.mismatchedIds shouldBe setOf(2L)

        val second = TrackerSheetPresentation(listOf(one, two), 2, format, emptySet())
        second.primary shouldBe two
        second.supportsScore shouldBe true
        second.score shouldBe "5.0"
        second.chapters shouldBe "8/100"
        second.startDate shouldBe "02.01.1970"
        second.finishDate shouldBe null
        second.mismatchedIds shouldBe setOf(1L)
    }

    @Test
    fun `without an applicable preferred tracker the card follows the furthest progress and marks none`() {
        val one = item(1, progress = 2.0)
        val two = item(2, progress = 9.0, total = 0)
        val state = TrackerSheetPresentation(listOf(one, two, TrackItem(null, tracker(3))), 3, format, emptySet())
        state.primary shouldBe two
        state.preferredTrackerId shouldBe null
        state.chapters shouldBe "9"
        state.bound shouldBe listOf(one, two)
    }

    @Test
    fun `failures only mark linked trackers`() {
        val state = TrackerSheetPresentation(listOf(item(1), item(2)), null, format, setOf(2L, 5L))
        state.errorIds shouldBe setOf(2L)
    }

    @Test
    fun `unset or blank scores use the placeholder and star scores get no extra star`() {
        TrackerSheetPresentation(listOf(item(1)), 1, format, emptySet()).run {
            status shouldBe MR.strings.reading
            score shouldBe null
            appendScoreStar shouldBe false
        }
        TrackerSheetPresentation(listOf(item(1, score = 3.0, displayScore = "★★★")), 1, format, emptySet()).run {
            score shouldBe "★★★"
            appendScoreStar shouldBe false
        }
        TrackerSheetPresentation(listOf(item(1, score = 3.0, displayScore = "3")), 1, format, emptySet())
            .appendScoreStar shouldBe true
        TrackerSheetPresentation(listOf(item(1, score = 3.0, displayScore = " ")), 1, format, emptySet())
            .score shouldBe null
    }

    @Test
    fun `icons open and copy outside edit mode, and change the entry or the preferred tracker in it`() {
        val bound = item(1)
        val untracked = TrackItem(null, tracker(2))
        val enhanced = TrackItem(bound.track, mockk<Tracker>(moreInterfaces = *arrayOf(EnhancedTracker::class)))

        bound.unifiedIconClickAction(editMode = false) shouldBe UnifiedTrackerIconAction.OPEN
        bound.unifiedIconLongPressAction(editMode = false) shouldBe UnifiedTrackerIconAction.COPY_LINK
        bound.unifiedIconClickAction(editMode = true) shouldBe UnifiedTrackerIconAction.SEARCH
        bound.unifiedIconLongPressAction(editMode = true) shouldBe UnifiedTrackerIconAction.SET_PREFERRED

        untracked.unifiedIconClickAction(editMode = false) shouldBe UnifiedTrackerIconAction.SEARCH
        untracked.unifiedIconClickAction(editMode = true) shouldBe UnifiedTrackerIconAction.SEARCH
        untracked.unifiedIconLongPressAction(editMode = true) shouldBe UnifiedTrackerIconAction.NONE

        enhanced.unifiedIconClickAction(editMode = true) shouldBe UnifiedTrackerIconAction.NONE
        enhanced.unifiedIconLongPressAction(editMode = true) shouldBe UnifiedTrackerIconAction.SET_PREFERRED
    }

    private fun untracked(id: Long) = TrackItem(null, tracker(id))

    @Test
    fun `an untracked tracker wears the plus badge in a single tracker list too`() {
        val linked = item(1)
        val missing = untracked(2)
        val presentation = TrackerSheetPresentation(listOf(linked, missing), 1, format, emptySet())

        presentation.bound.size shouldBe 1
        presentation.badgeFor(missing) shouldBe TrackerBadge.UNTRACKED
        presentation.badgeFor(linked) shouldBe TrackerBadge.PREFERRED
    }

    @Test
    fun `badges of linked trackers keep their order and untracked is no warning`() {
        val preferred = item(1)
        val behind = item(2, progress = 1.0)
        val failed = item(3)
        val missing = untracked(4)
        val presentation = TrackerSheetPresentation(listOf(preferred, behind, failed, missing), 1, format, setOf(3L, 4L))

        presentation.badgeFor(preferred) shouldBe TrackerBadge.PREFERRED
        presentation.badgeFor(behind) shouldBe TrackerBadge.MISMATCH
        presentation.badgeFor(failed) shouldBe TrackerBadge.ERROR
        // even a failure recorded for it (a failed refresh) does not turn an unlinked tracker into an error
        presentation.badgeFor(missing) shouldBe TrackerBadge.UNTRACKED
        presentation.errorIds shouldBe setOf(3L)
    }

    @Test
    fun `a linked tracker is never shown as untracked and a healthy one has no badge`() {
        val one = item(1)
        val two = item(2)
        val presentation = TrackerSheetPresentation(listOf(one, two), null, format, emptySet())

        presentation.badgeFor(one) shouldBe TrackerBadge.NONE
        presentation.badgeFor(two) shouldBe TrackerBadge.NONE
    }

    @Test
    fun `an untracked icon still opens the link search`() {
        untracked(2).unifiedIconClickAction(editMode = false) shouldBe UnifiedTrackerIconAction.SEARCH
        untracked(2).unifiedIconClickAction(editMode = true) shouldBe UnifiedTrackerIconAction.SEARCH
    }
}
// KNS <--
