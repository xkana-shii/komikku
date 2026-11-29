package eu.kanade.tachiyomi.data.updater

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import eu.kanade.tachiyomi.util.lang.Hash
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeBytes

// KNS --> Exercise the validation also used by delayed notification Install actions.
class AppUpdateApkVerifierTest {
    @TempDir lateinit var tempDir: Path

    private val packageManager = mockk<PackageManager>()
    private val context = mockk<Context>()

    init {
        every { context.packageManager } returns packageManager
    }

    @Test
    fun `digest is checked over the current file before installation`() {
        val apk = tempDir.resolve("update.apk")
        val original = "original release".toByteArray()
        apk.writeBytes(original)
        archive("app.komikku.kns", "1.27.9")
        val digest = "sha256:${Hash.sha256(original)}"

        isValidUpdateApk(context, apk.toFile(), "app.komikku.kns", "v1.27.9", digest) shouldBe true
        apk.writeBytes("replacement release".toByteArray())
        isValidUpdateApk(context, apk.toFile(), "app.komikku.kns", "v1.27.9", digest) shouldBe false
        isValidUpdateApk(context, apk.toFile(), "app.komikku.kns", "v1.27.9", "sha256:bad") shouldBe false
    }

    @Test
    fun `preview package and digestless release version must both match`() {
        val apk = tempDir.resolve("preview.apk")
        apk.writeBytes("preview release".toByteArray())
        archive("app.komikku.kns.beta", "1.27.9-1234")

        isValidUpdateApk(context, apk.toFile(), "app.komikku.kns.beta", "r1234", null) shouldBe true
        isValidUpdateApk(context, apk.toFile(), "app.komikku.kns", "r1234", null) shouldBe false
        isValidUpdateApk(context, apk.toFile(), "app.komikku.kns.beta", "r1235", null) shouldBe false
    }

    private fun archive(packageName: String, versionName: String) {
        val archiveInfo = PackageInfo().apply {
            this.packageName = packageName
            this.versionName = versionName
        }
        every { packageManager.getPackageArchiveInfo(any<String>(), any<Int>()) } returns archiveInfo
    }
}
// KNS <--
