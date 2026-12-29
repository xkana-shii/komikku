// KNS -->
package eu.kanade.tachiyomi.data.track.mangabaka

import eu.kanade.tachiyomi.data.track.mangabaka.dto.MangaBakaCover
import eu.kanade.tachiyomi.data.track.mangabaka.dto.MangaBakaItem
import eu.kanade.tachiyomi.data.track.mangabaka.dto.MangaBakaItemTitle
import eu.kanade.tachiyomi.data.track.mangabaka.dto.MangaBakaPublishData
import eu.kanade.tachiyomi.data.track.mangabaka.dto.MangaBakaScaledCover
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MangaBakaTitleTest {
    private fun title(language: String, native: Boolean = false, primary: Boolean = true, title: String = language) =
        MangaBakaItemTitle(language, if (native) listOf("native") else emptyList(), title, primary)

    private fun best(type: String?, vararg titles: MangaBakaItemTitle, language: String? = null) = MangaBakaItem(
        id = 1,
        cover = MangaBakaCover(x250 = MangaBakaScaledCover(null)),
        authors = null,
        artists = null,
        description = null,
        published = MangaBakaPublishData(null),
        type = type,
        originalLanguage = language,
        rating = null,
        titles = titles.toList(),
    ).chooseBestTitle()

    @Test
    fun `a manhwa without an English title uses its romanized Korean one`() {
        // https://mangabaka.org/manhwa/582402
        best(
            "manhwa",
            title("ko", native = true, title = "스탠바이"),
            title("ko", primary = false, title = "스탠바이(Stand By)"),
            title("ko-Latn", native = true, title = "Stand By"),
            title("ja", title = "Stand By：スタンド・バイ"),
        ) shouldBe "Stand By"
    }

    @Test
    fun `English always comes first`() {
        best("manhwa", title("ko-Latn", native = true), title("en")) shouldBe "en"
        best("manga", title("ja-Latn", native = true), title("en")) shouldBe "en"
    }

    @Test
    fun `every language uses its own romanization, then its own writing`() {
        best("manga", title("ko-Latn"), title("ja", native = true), title("ja-Latn", native = true)) shouldBe "ja-Latn"
        best("manhua", title("ja-Latn"), title("zh", native = true), title("zh-Latn", native = true)) shouldBe "zh-Latn"
        best("other", title("ja-Latn"), title("th", native = true), title("th-Latn", native = true)) shouldBe "th-Latn"
        best("manhwa", title("ja-Latn"), title("ko", native = true)) shouldBe "ko"
        best("manhua", title("ja"), title("zh-Hant", native = true)) shouldBe "zh-Hant"
    }

    @Test
    fun `the listed original language wins over native titles and the type`() {
        val titles = arrayOf(title("ja", native = true), title("ja-Latn", native = true), title("ko-Latn"))
        best("manga", *titles, language = "ko") shouldBe "ko-Latn"
        best("manga", *titles, language = "") shouldBe "ja-Latn"
        best("manhua", title("ja-Latn"), title("zh-Hant"), language = "zh-Hant") shouldBe "zh-Hant"
    }

    @Test
    fun `the type tells the language when the native titles don't`() {
        best("manhwa", title("ja-Latn"), title("ko-Latn")) shouldBe "ko-Latn"
        best("manhwa", title("ja", native = true), title("ko", native = true), title("ja-Latn")) shouldBe "ko"
    }

    @Test
    fun `a novel follows its native title`() {
        best("novel", title("ja-Latn"), title("ko", native = true), title("ko-Latn", native = true)) shouldBe "ko-Latn"
    }

    @Test
    fun `other languages are only used when there is nothing better`() {
        best("manhwa", title("ja")) shouldBe "ja"
        best(null, title("ko"), title("ja")) shouldBe "ja"
        best(null, title("fr")) shouldBe "fr"
    }
}
// KNS <--
