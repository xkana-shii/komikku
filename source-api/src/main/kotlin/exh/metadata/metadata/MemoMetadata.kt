package exh.metadata.metadata

import exh.metadata.metadata.base.RaisedTag
import exh.metadata.metadata.base.RaisedTitle
import kotlinx.serialization.InternalSerializationApi
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.serializer
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import kotlin.reflect.KClass

/**
 * SY-specific file
 */
private const val MEMO_METADATA_KEY = "tachiyomi.sy.metadata"

// KUN -->
// The memo can hold keys from other namespaces too, so callers merge this object into the
// memo (withSyMetadata) rather than replacing it wholesale.
fun RaisedSearchMetadata.toMemoMetadata(): JsonObject =
    RaisedSearchMetadata.metadataJson.encodeToJsonElement(this).jsonObject

/**
 * **Test-only.** This replaces the whole memo, dropping every key from other namespaces — production
 * must use `withSyMetadata(metadata.toMemoMetadata())` instead.
 */
fun RaisedSearchMetadata.toMemo(): JsonObject = buildJsonObject {
    put(MEMO_METADATA_KEY, toMemoMetadata())
}
// KUN <--

data class SyMetadata(val json: JsonObject)

fun JsonObject.withSyMetadata(metadata: JsonObject): JsonObject =
    JsonObject(this + mapOf(MEMO_METADATA_KEY to metadata))

// KUN -->
// Safe cast: the memo may come from a peer (sync/backup) that wrote the key as a JSON string
// (SQLite >= 3.54 stores a subquery-valued json_set argument that way). `.jsonObject` would throw
// a ClassCastException and abort the whole restore; treat any non-object value as absent instead.
fun JsonObject.syMetadata(): SyMetadata? = (this[MEMO_METADATA_KEY] as? JsonObject)?.let(::SyMetadata)
// KUN <--

// KUN -->
fun JsonObject.syMetadataUploader(): String? =
    syMetadata()?.json?.get("uploader")?.jsonPrimitive?.contentOrNull
// KUN <--

/**
 * Extracts the tags and titles from the memo's SY metadata without raising to a concrete subclass.
 */
fun JsonObject.syMetadataTagsTitles(): Pair<List<RaisedTag>, List<RaisedTitle>> {
    val meta = syMetadata()?.json ?: return emptyList<RaisedTag>() to emptyList<RaisedTitle>()
    val json = RaisedSearchMetadata.metadataJson
    val tags = (meta["tags"] as? JsonArray)
        ?.mapNotNull { runCatching { json.decodeFromJsonElement<RaisedTag>(it) }.getOrNull() }
        ?: emptyList()
    val titles = (meta["titles"] as? JsonArray)
        ?.mapNotNull { runCatching { json.decodeFromJsonElement<RaisedTitle>(it) }.getOrNull() }
        ?: emptyList()
    return tags to titles
}

@OptIn(InternalSerializationApi::class)
fun <T : RaisedSearchMetadata> JsonObject.raiseMetadata(clazz: KClass<T>): T? =
    syMetadata()?.raiseMetadata(clazz)

@OptIn(InternalSerializationApi::class)
fun <T : RaisedSearchMetadata> SyMetadata.raiseMetadata(clazz: KClass<T>): T? =
    runCatching {
        RaisedSearchMetadata.metadataJson.decodeFromJsonElement(clazz.serializer(), json)
    }.onFailure {
        logcat(LogPriority.WARN, it) { "Failed to raise metadata" }
    }.getOrNull()
