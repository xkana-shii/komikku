package eu.kanade.tachiyomi.util.lang

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeBytes

// KNS -->
class HashIntegrityTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `GitHub asset digest is parsed without accepting malformed metadata`() {
        val expected = Hash.sha256("release apk")
        Hash.extractSha256("sha256:$expected") shouldBe expected
        Hash.extractSha256(expected.uppercase()) shouldBe expected
        Hash.extractSha256("sha256:wrong") shouldBe null
        Hash.extractSha256("sha512:$expected") shouldBe null
    }

    @Test
    fun `file digest covers the complete APK without loading it into memory`() {
        val bytes = ByteArray(32_769) { it.toByte() }
        val file = tempDir.resolve("update.apk")
        file.writeBytes(bytes)
        Hash.sha256(file.toFile()) shouldBe Hash.sha256(bytes)
        file.writeBytes(bytes + 1.toByte())
        (Hash.sha256(file.toFile()) == Hash.sha256(bytes)) shouldBe false
    }
}
// KNS <--
