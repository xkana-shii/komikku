package eu.kanade.tachiyomi.data.backup.models

import eu.kanade.tachiyomi.data.backup.models.metadata.BackupSearchMetadata
import eu.kanade.tachiyomi.data.backup.models.metadata.BackupSearchTag
import eu.kanade.tachiyomi.data.backup.models.metadata.BackupSearchTitle
import exh.metadata.metadata.EHentaiSearchMetadata
import exh.metadata.metadata.raiseMetadata
import exh.metadata.metadata.syMetadata
import exh.metadata.metadata.syMetadataTagsTitles
import exh.metadata.metadata.toMemo
import exh.metadata.metadata.withSyMetadata
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Test

/**
 * A backup written before metadata moved into `manga.memo` carries it in field 601 instead; the
 * restorer folds [BackupFlatMetadata.toMemoMetadata] into the memo, so the shape it produces must be
 * one the memo's readers (`syMetadata`, `syMetadataTagsTitles`, `raiseMetadata`) understand.
 */
class BackupFlatMetadataTest {

    private val flat = BackupFlatMetadata(
        searchMetadata = BackupSearchMetadata(
            uploader = "u",
            extra = """{"gToken":"tok"}""",
            extraVersion = 3,
            indexedExtra = "g1",
        ),
        searchTags = listOf(
            BackupSearchTag(namespace = "artist", name = "art", type = 0),
            BackupSearchTag(namespace = null, name = "solo", type = 1),
        ),
        searchTitles = listOf(BackupSearchTitle(title = "Title", type = 0)),
    )

    @Test
    fun `a legacy flat payload raises to EH metadata through the memo`() {
        val memo = JsonObject(emptyMap()).withSyMetadata(flat.toMemoMetadata())

        memo.syMetadata().shouldNotBeNull()
        val raised = memo.raiseMetadata(EHentaiSearchMetadata::class).shouldNotBeNull()
        raised.gId shouldBe "g1"
        raised.gToken shouldBe "tok"
        raised.uploader shouldBe "u"
        raised.version shouldBe 3
        raised.title shouldBe "Title"
        raised.tags.map { Triple(it.namespace, it.name, it.type) } shouldBe listOf(
            Triple("artist", "art", 0),
            Triple(null, "solo", 1),
        )
        raised.titles.map { it.title to it.type } shouldBe listOf("Title" to 0)
    }

    @Test
    fun `the flat payload spreads its extra fields at the metadata's top level`() {
        // The memo reader decodes the payload as the metadata itself, so a nested "extra" object (or
        // the old backup wrapper fields) would drop gToken and every other subclass field.
        val inner = flat.toMemoMetadata()

        inner.keys shouldBe setOf("gToken", "version", "uploader", "gId", "tags", "titles")
        inner["version"] shouldBe JsonPrimitive(3)
        inner["gId"] shouldBe JsonPrimitive("g1")
    }

    @Test
    fun `tags and titles are readable from the memo without raising`() {
        val memo = JsonObject(emptyMap()).withSyMetadata(flat.toMemoMetadata())

        val (tags, titles) = memo.syMetadataTagsTitles()

        tags.map { it.namespace to it.name } shouldBe listOf("artist" to "art", null to "solo")
        titles.map { it.title to it.type } shouldBe listOf("Title" to 0)
    }

    @Test
    fun `the memo keeps other top-level keys and wraps the metadata under the SY key`() {
        val inner = flat.toMemoMetadata()

        val memo = JsonObject(mapOf("other" to JsonPrimitive(1))).withSyMetadata(inner)

        memo.keys shouldBe setOf("other", MEMO_KEY)
        memo["other"] shouldBe JsonPrimitive(1)
        memo[MEMO_KEY] shouldBe inner
        memo.syMetadata()!!.json shouldBe inner
    }

    @Test
    fun `toMemo wraps a raised metadata instance under the SY key`() {
        val raised = JsonObject(emptyMap())
            .withSyMetadata(flat.toMemoMetadata())
            .raiseMetadata(EHentaiSearchMetadata::class)
            .shouldNotBeNull()

        val memo = raised.toMemo()

        memo.keys shouldBe setOf(MEMO_KEY)
        memo[MEMO_KEY]!!.jsonObject.keys.containsAll(listOf("gId", "tags", "titles")) shouldBe true
        memo.raiseMetadata(EHentaiSearchMetadata::class).shouldNotBeNull().gId shouldBe "g1"
        memo.syMetadataTagsTitles().first.map { it.name } shouldBe listOf("art", "solo")
    }

    @Test
    fun `an empty or blank extra object still folds into a valid memo`() {
        listOf("", "   ").forEach { extra ->
            val memo = JsonObject(emptyMap()).withSyMetadata(
                BackupFlatMetadata(searchMetadata = BackupSearchMetadata(extra = extra)).toMemoMetadata(),
            )

            val inner = memo.syMetadata().shouldNotBeNull().json
            inner.keys shouldBe setOf("version", "tags", "titles")
            inner["version"] shouldBe JsonPrimitive(0)
            inner["tags"] shouldBe JsonArray(emptyList())
            inner["titles"] shouldBe JsonArray(emptyList())

            // No uploader/indexedExtra in the payload means the memo has no keys for them either,
            // and raising still succeeds with those fields null.
            inner.containsKey("uploader") shouldBe false
            inner.containsKey("gId") shouldBe false
            val raised = memo.raiseMetadata(EHentaiSearchMetadata::class).shouldNotBeNull()
            raised.gId shouldBe null
            raised.uploader shouldBe null
            raised.tags shouldBe emptyList()
            raised.getTitleOfType(0) shouldBe null
        }
    }

    @Test
    fun `a stringified SY metadata value is treated as absent instead of crashing`() {
        // A peer may have folded via SQLite >= 3.54, which writes a subquery-valued json_set
        // argument as an escaped JSON string; the reader must not throw on it.
        val memo = JsonObject(mapOf(MEMO_KEY to JsonPrimitive("""{"uploader":"u"}""")))

        memo.syMetadata() shouldBe null
        memo.raiseMetadata(EHentaiSearchMetadata::class) shouldBe null
        memo.syMetadataTagsTitles().first shouldBe emptyList()
        memo.syMetadataTagsTitles().second shouldBe emptyList()
    }

    private companion object {
        // Duplicated on purpose: this literal is the on-wire memo key the rest of the app reads.
        const val MEMO_KEY = "tachiyomi.sy.metadata"
    }
}
