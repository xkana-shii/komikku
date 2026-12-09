package eu.kanade.tachiyomi.data.sync.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * The extra-headers setting is one comma-separated line in front of a sync server. What these catch:
 * an extra header that duplicates a header the client sets itself (sent twice on the wire), an
 * invalid entry that is sent instead of reported, and a valid pair whose value contains a colon
 * (split wrongly).
 */
class SyncExtraHeadersTest {

    @Test
    fun `pairs are trimmed and empty entries are dropped`() {
        assertEquals(
            listOf("CF-Access-Client-Id" to "id.access", "CF-Access-Client-Secret" to "s3cr:et"),
            extraHeaderPairs("CF-Access-Client-Id: id.access,,  CF-Access-Client-Secret:  s3cr:et  ,"),
        )
    }

    @Test
    fun `an entry without a name is refused`() {
        val failure = runCatching { extraHeaderPairs("just-a-token") }.exceptionOrNull()

        assertEquals(INVALID_EXTRA_HEADER_MESSAGE, failure?.message)
    }

    @Test
    fun `a value that cannot be sent is refused`() {
        val failure = runCatching { extraHeaderPairs("X-Key: to\u0000ken") }.exceptionOrNull()

        assertEquals(INVALID_EXTRA_HEADER_MESSAGE, failure?.message)
    }

    @Test
    fun `a header the client sends itself is refused by name`() {
        listOf("x-api-token", "Content-Encoding", "X-Sync-Cursor", "X-Device-Name").forEach { name ->
            val failure = runCatching { extraHeaderPairs("$name: value") }.exceptionOrNull()

            assertEquals(clientHeaderMessage(name), failure?.message, name)
        }
    }
}
