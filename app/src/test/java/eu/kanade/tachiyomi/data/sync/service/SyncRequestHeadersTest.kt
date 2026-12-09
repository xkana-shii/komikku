package eu.kanade.tachiyomi.data.sync.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Every SyncYomi request identifies the app and its version, so the server can tell which client
 * sent a request and which builds a problem was seen on. Catch: a request that goes out without
 * them (the server cannot attribute it), and a request that sends the token twice because the
 * identity headers are no longer reserved names.
 */
class SyncRequestHeadersTest {

    private fun headers(
        extraHeadersEnabled: Boolean = false,
        extraHeaders: String = "",
    ) = syncRequestHeaders(
        apiKey = "secret",
        deviceId = "device-1",
        deviceName = "Pixel",
        appVersion = "1.14.1-1234",
        extraHeadersEnabled = extraHeadersEnabled,
        extraHeaders = extraHeaders,
    ).build()

    @Test
    fun `a request names the app and its version next to the device identity`() {
        val headers = headers()

        assertEquals(SYNC_APP_NAME, headers["X-App-Name"])
        assertEquals("1.14.1-1234", headers["X-App-Version"])
        assertEquals("secret", headers["X-API-Token"])
        assertEquals("device-1", headers["X-Device-ID"])
        assertEquals("Pixel", headers["X-Device-Name"])
    }

    @Test
    fun `the extra headers are sent next to the client's own while the switch is on`() {
        val headers = headers(extraHeadersEnabled = true, extraHeaders = "CF-Access-Client-Id: id, CF-Access-Client-Secret: s3cr")

        assertEquals("id", headers["CF-Access-Client-Id"])
        assertEquals("s3cr", headers["CF-Access-Client-Secret"])
        assertEquals(1, headers.values("X-Device-ID").size)
    }

    @Test
    fun `an extra header that would send a client header twice fails by name`() {
        val failure = runCatching {
            headers(extraHeadersEnabled = true, extraHeaders = "x-app-name: other")
        }.exceptionOrNull()

        assertEquals(clientHeaderMessage("x-app-name"), failure?.message)
    }

    @Test
    fun `the extra headers are neither sent nor checked while the switch is off`() {
        val headers = headers(extraHeadersEnabled = false, extraHeaders = "X-Proxy: token, not-a-header")

        assertTrue(headers.names().none { it.startsWith("X-Proxy") })
    }
}
