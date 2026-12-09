// KUN -->
package eu.kanade.tachiyomi.data.library

import exh.metadata.metadata.syMetadata
import exh.metadata.metadata.withSyMetadata
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Test

/**
 * Guards the follows-sync memo write. The follows list builds a bare `MangaDexSearchMetadata` whose
 * serialization also carries empty tags/titles and version 0, so only its `followStatus` may be
 * folded into the memo the details parse already stored — and an unchanged memo must not be written,
 * or every followed entry is stamped `last_modified_at` and re-uploaded on every follows sync.
 */
class FollowStatusMemoTest {

    @Test
    fun `merging a follow status keeps the parsed metadata`() {
        val memo = JsonObject(mapOf("other" to JsonPrimitive("kept"), "version" to JsonPrimitive(7)))
            .withSyMetadata(PARSED_METADATA)

        val merged = memo.withFollowStatus(2)

        val sy = merged.syMetadata()!!.json
        // The follow status is the only thing the follows list brings...
        sy["followStatus"] shouldBe JsonPrimitive(2)
        // ...and everything the details parse stored survives the fold.
        sy["mdUuid"] shouldBe JsonPrimitive("uuid-1")
        sy["uploader"] shouldBe JsonPrimitive("u")
        sy["tags"] shouldBe PARSED_METADATA["tags"]
        sy["titles"] shouldBe PARSED_METADATA["titles"]
        // Other memo namespaces are untouched too.
        merged["other"] shouldBe JsonPrimitive("kept")
        merged["version"] shouldBe JsonPrimitive(7)
    }

    @Test
    fun `an unchanged follow status returns the same memo`() {
        val memo = JsonObject(emptyMap()).withSyMetadata(
            json("""{"mdUuid":"uuid-1","followStatus":5}"""),
        )

        // Same instance: the caller compares the result to the input and skips the DB write.
        memo.withFollowStatus(5) shouldBeSameInstanceAs memo
    }

    @Test
    fun `a null follow status leaves the memo untouched`() {
        val memo = JsonObject(emptyMap()).withSyMetadata(json("""{"mdUuid":"uuid-1"}"""))

        memo.withFollowStatus(null) shouldBeSameInstanceAs memo
    }

    @Test
    fun `a memo without SY metadata gains only the follow status`() {
        val memo = JsonObject(mapOf("other" to JsonPrimitive("kept")))

        val merged = memo.withFollowStatus(2)

        merged.syMetadata()!!.json.keys shouldBe setOf("followStatus")
        merged.syMetadata()!!.json["followStatus"] shouldBe JsonPrimitive(2)
        // The pre-existing namespace survives next to the new SY object.
        merged["other"] shouldBe JsonPrimitive("kept")
    }

    private fun json(value: String): JsonObject = Json.parseToJsonElement(value).jsonObject

    private companion object {
        val PARSED_METADATA = Json.parseToJsonElement(
            """{"mdUuid":"uuid-1","uploader":"u","tags":[{"namespace":"ns","name":"tag","type":1}],"titles":[{"title":"Alt","type":1}],"version":3}""",
        ).jsonObject
    }
}
// KUN <--
