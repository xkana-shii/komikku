// KNS -->
package tachiyomi.core.metadata.comicinfo

import eu.kanade.tachiyomi.source.model.SManga
import io.kotest.matchers.shouldBe
import nl.adaptivity.xmlutil.ExperimentalXmlUtilApi
import nl.adaptivity.xmlutil.core.KtXmlReader
import nl.adaptivity.xmlutil.core.KtXmlWriter
import nl.adaptivity.xmlutil.serialization.XML
import org.junit.jupiter.api.Test
import java.io.StringReader
import java.io.StringWriter

@OptIn(ExperimentalXmlUtilApi::class)
class ComicInfoDetailsTest {

    private val xml = XML {
        defaultPolicy {
            ignoreUnknownChildren()
        }
        autoPolymorphic = true
    }

    // Android's own XML parser isn't there in unit tests
    private fun write(comicInfo: ComicInfo): String {
        val out = StringWriter()
        KtXmlWriter(out, isRepairNamespaces = true).use {
            xml.encodeToWriter(it, ComicInfo.serializer(), comicInfo)
        }
        return out.toString()
    }

    private fun read(text: String) = SManga.create().apply {
        title = "Series"
        copyFromComicInfo(xml.decodeFromReader(ComicInfo.serializer(), KtXmlReader(StringReader(text))))
    }

    @Test
    fun `ratings and other titles survive being written and read`() {
        val manga = SManga.create().apply {
            title = "Series"
            altTitles = listOf("Other, with a comma", "別名")
            contentRating = SManga.ContentRating.Mature
            rating = SManga.Rating(83)
        }

        val restored = read(write(manga.getComicInfo()))

        restored.altTitles shouldBe manga.altTitles
        restored.contentRating shouldBe SManga.ContentRating.Mature
        restored.rating?.score shouldBe 83
    }

    @Test
    fun `other titles this app wrote in one element are still read`() {
        read(
            """<ComicInfo xmlns:mh="http://www.w3.org/2001/XMLSchema"><Series>Series</Series>""" +
                "<mh:AlternativeTitlesMihon>Other, with a comma\n別名</mh:AlternativeTitlesMihon></ComicInfo>",
        ).altTitles shouldBe listOf("Other, with a comma", "別名")
    }

    @Test
    fun `a file by another app is read, and values that make no sense are ignored`() {
        val tagged = read(
            """
            <ComicInfo>
                <Series>Series</Series><LocalizedSeries>Localized</LocalizedSeries>
                <AgeRating>Teen</AgeRating><CommunityRating>4.5</CommunityRating><Notes>Tagged by an app</Notes>
            </ComicInfo>
            """.trimIndent(),
        )
        tagged.altTitles shouldBe listOf("Localized")
        tagged.contentRating shouldBe SManga.ContentRating.Teen
        tagged.rating?.score shouldBe 90

        val odd = read(
            "<ComicInfo><LocalizedSeries>Series</LocalizedSeries><AgeRating>Unknown</AgeRating>" +
                "<CommunityRating>great</CommunityRating></ComicInfo>",
        )
        odd.altTitles shouldBe emptyList()
        odd.contentRating shouldBe null
        odd.rating shouldBe null
    }
}
// KNS <--
