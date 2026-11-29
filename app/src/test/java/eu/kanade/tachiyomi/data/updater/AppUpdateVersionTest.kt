package eu.kanade.tachiyomi.data.updater

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

// KNS -->
class AppUpdateVersionTest {
    @Test
    fun `stable and preview tags match their APK version`() {
        matchesUpdateVersion("1.27.9", "v1.27.9") shouldBe true
        matchesUpdateVersion("1.27.9-1234", "r1234") shouldBe true
        matchesUpdateVersion("1.27.9-1234", "r1235") shouldBe false
        matchesUpdateVersion("1.27.8", "v1.27.9") shouldBe false
        matchesUpdateVersion(null, "v1.27.9") shouldBe false
        previewPackageName("app.komikku.kns") shouldBe "app.komikku.kns.beta"
        previewPackageName("app.komikku.kns.dev") shouldBe "app.komikku.kns.beta"
        previewPackageName("app.komikku.kns.beta") shouldBe "app.komikku.kns.beta"
    }
}
// KNS <--
