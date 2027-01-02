// KNS -->
package eu.kanade.tachiyomi.ui.reader.setting

import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode.AUTO
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode.CONTINUOUS_VERTICAL
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode.DEFAULT
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode.LEFT_TO_RIGHT
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode.RIGHT_TO_LEFT
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode.VERTICAL
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode.WEBTOON
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.PreferredReadingMode

class ReadingModeResolveTest {

    private fun resolve(
        manga: ReadingMode,
        default: ReadingMode,
        source: PreferredReadingMode? = null,
        tags: ReadingMode? = null,
    ) = ReadingMode.resolve(
        Manga.create().copy(viewerFlags = manga.flagValue.toLong(), preferredReadingMode = source),
        default.flagValue,
        tags?.flagValue,
    )

    @Test
    fun `a mode picked for the entry always wins`() {
        resolve(VERTICAL, AUTO, PreferredReadingMode.LongStrip, WEBTOON) shouldBe VERTICAL
    }

    @Test
    fun `Auto follows the source, then the tags, then the default`() {
        resolve(AUTO, VERTICAL, PreferredReadingMode.LeftToRight, WEBTOON) shouldBe LEFT_TO_RIGHT
        resolve(AUTO, VERTICAL, null, WEBTOON) shouldBe WEBTOON
        resolve(AUTO, VERTICAL) shouldBe VERTICAL
        resolve(AUTO, AUTO) shouldBe RIGHT_TO_LEFT
    }

    @Test
    fun `an Auto default applies to entries without a mode`() {
        resolve(DEFAULT, AUTO, PreferredReadingMode.LongStrip) shouldBe WEBTOON
        resolve(DEFAULT, AUTO, PreferredReadingMode.RightToLeft, WEBTOON) shouldBe RIGHT_TO_LEFT
        resolve(DEFAULT, AUTO, null, WEBTOON) shouldBe WEBTOON
    }

    @Test
    fun `a fixed default ignores the source and keeps auto webtoon`() {
        resolve(DEFAULT, CONTINUOUS_VERTICAL, PreferredReadingMode.RightToLeft) shouldBe CONTINUOUS_VERTICAL
        resolve(DEFAULT, RIGHT_TO_LEFT, null, WEBTOON) shouldBe WEBTOON
    }

    @Test
    fun `every mode fits the stored mask and has its own value`() {
        ReadingMode.entries.all { it.flagValue and ReadingMode.MASK == it.flagValue } shouldBe true
        ReadingMode.entries.map { it.flagValue }.distinct().size shouldBe ReadingMode.entries.size
    }
}
// KNS <--
