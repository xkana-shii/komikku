// KUN -->
package eu.kanade.tachiyomi.data.sync.service

import okhttp3.Headers
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * The merge request names the manga fields it carries, so a server can keep the ones an upload
 * leaves out; without them no such header is sent.
 */
class SyncKnownFieldsHeaderTest {

    @Test
    fun `a merge with known fields names them in the header`() {
        val headers = mergeRequestHeaders(
            base = Headers.Builder(),
            cursor = 3,
            full = false,
            knownFields = "manga=1,2,106,109",
        ).build()

        assertEquals("manga=1,2,106,109", headers["X-Sync-Known-Fields"])
    }

    @Test
    fun `a merge without known fields sends no fields header and keeps the other headers`() {
        val headers = mergeRequestHeaders(
            base = Headers.Builder(),
            cursor = 3,
            full = true,
            deletedCategories = setOf("7"),
            deletedSourceCategories = setOf("9"),
            knownFields = null,
        ).build()

        assertNull(headers["X-Sync-Known-Fields"])
        assertEquals("3", headers["X-Sync-Cursor"])
        assertEquals("true", headers["X-Sync-Full"])
        assertEquals("gzip", headers["Content-Encoding"])
        assertEquals("7", headers["X-Sync-Deleted-Categories"])
        assertEquals("9", headers["X-Sync-Deleted-Source-Categories"])
    }
}
// KUN <--
