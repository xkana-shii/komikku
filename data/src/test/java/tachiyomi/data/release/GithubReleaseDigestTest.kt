package tachiyomi.data.release

import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test

// KNS -->
class GithubReleaseDigestTest {
    @Test
    fun `GitHub release asset keeps its digest beside its download URL`() {
        val release = Json.decodeFromString<GithubRelease>(
            """{
                "tag_name":"v1.2.3",
                "body":"Release notes",
                "html_url":"https://github.com/xkana-shii/komikku/releases/tag/v1.2.3",
                "assets":[{"name":"app-arm64-v8a.apk","browser_download_url":"https://example.org/app.apk","digest":"sha256:${"a".repeat(64)}"}]
            }""",
        )
        release.assets.single().downloadLink shouldBe "https://example.org/app.apk"
        release.assets.single().digest shouldBe "sha256:${"a".repeat(64)}"
    }
}
// KNS <--
