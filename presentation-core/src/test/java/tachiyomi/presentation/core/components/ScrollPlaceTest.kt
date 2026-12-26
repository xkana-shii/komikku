package tachiyomi.presentation.core.components

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

// KNS -->
class ScrollPlaceTest {

    private val keys = ('a'..'j').map { it.toString() }

    // One leading item (a header), then the keys. d, e and f are on screen, d partly scrolled off.
    private val anchors = captureAnchors(listOf(4 to -20, 5 to 80, 6 to 180), itemCount = 11, keys = keys)

    @Test
    fun `visible items are captured relative to the keys`() {
        anchors shouldBe listOf(ScrollAnchor("d", 3, -20), ScrollAnchor("e", 4, 80), ScrollAnchor("f", 5, 180))
    }

    @Test
    fun `unchanged content comes back to the same place`() {
        resolveAnchors(anchors, keys) shouldBe (3 to -20)
    }

    @Test
    fun `new content above moves the place down with the content`() {
        resolveAnchors(anchors, listOf("x", "y") + keys) shouldBe (5 to -20)
    }

    @Test
    fun `an item that moved to the top does not take the place with it`() {
        resolveAnchors(anchors, listOf("d") + (keys - "d")) shouldBe (4 to 80)
    }

    @Test
    fun `a removed item falls back to the next one that was on screen`() {
        resolveAnchors(anchors, keys - "d") shouldBe (3 to 80)
    }

    @Test
    fun `nothing is resolved when no shown item is left`() {
        resolveAnchors(anchors, listOf("x", "y")) shouldBe null
    }

    @Test
    fun `items without a key and items before the keys are never anchors`() {
        captureAnchors(listOf(0 to 0, 1 to 50, 2 to 100), itemCount = 3, keys = listOf(null, "a")) shouldBe
            listOf(ScrollAnchor("a", 1, 100))
    }
}
// KNS <--
