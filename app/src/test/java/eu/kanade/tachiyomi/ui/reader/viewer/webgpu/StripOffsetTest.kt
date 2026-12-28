// KNS -->
package eu.kanade.tachiyomi.ui.reader.viewer.webgpu

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class StripOffsetTest {

    @Test
    fun `a strip that isn't zoomed in stays centred`() {
        assertEquals(0f, clampStripOffset(0.4f, 1f), 0.0001f)
        assertEquals(0f, clampStripOffset(-0.4f, 0.5f), 0.0001f)
    }

    @Test
    fun `a zoomed strip moves only to its edges`() {
        assertEquals(0.25f, clampStripOffset(0.4f, 2f), 0.0001f)
        assertEquals(-0.25f, clampStripOffset(-0.4f, 2f), 0.0001f)
        assertEquals(0.1f, clampStripOffset(0.1f, 2f), 0.0001f)
    }
}
// KNS <--
