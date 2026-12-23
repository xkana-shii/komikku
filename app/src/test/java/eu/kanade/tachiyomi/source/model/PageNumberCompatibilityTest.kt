// KUN -->
package eu.kanade.tachiyomi.source.model

import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test

@Suppress("DEPRECATION")
class PageNumberCompatibilityTest {

    @Test
    fun `the legacy getNumber JVM method returns the one-based index`() {
        val page = Page(index = 2, url = "https://page", imageUrl = "https://image", musicKey = null)

        val method = Page::class.java.getMethod("getNumber")
        method.returnType shouldBe Int::class.javaPrimitiveType
        method.invoke(page) shouldBe 3
        page.number shouldBe 3
        page.index shouldBe 2
    }

    @Test
    fun `the legacy uri constructor also numbers the page`() {
        val page = Page(index = 4, url = "https://page", imageUrl = null, uri = null)

        page.index shouldBe 4
        page.number shouldBe 5
    }

    @Test
    fun `a page created without an index throws the legacy-only error for number too`() {
        val page = Page("https://page", "https://image")

        val error = shouldThrow<IllegalStateException> { page.number }
        error.message shouldBe "Only available for a Page made with an index, as before tachiyomix 1.7"
    }

    @Test
    fun `ReaderPage keeps its number and overrides the Page getter`() {
        val readerPage = ReaderPage(index = 2)
        val asPage: Page = readerPage

        readerPage.number shouldBe 3
        asPage.number shouldBe 3
        Page::class.java.getMethod("getNumber").invoke(readerPage) shouldBe 3
    }

    @Test
    fun `the legacy index still round-trips through serialization`() {
        val page = Page(index = 2, url = "https://page", imageUrl = "https://image", musicKey = null)

        val encoded = Json.encodeToString(page)
        encoded shouldContain "\"index\":2"
        val decoded = Json.decodeFromString<Page>(encoded)
        decoded.index shouldBe 2
        decoded.number shouldBe 3
    }
}
// KUN <--
