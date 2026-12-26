package eu.kanade.tachiyomi.ui.base.place

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.serialization.KSerializer
import kotlinx.serialization.protobuf.ProtoBuf
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

// KNS -->
/**
 * What a screen's view model needs to come back as it was after Android closed the app in the background.
 *
 * [restored] is there before the view model is made, so it can start from it instead of loading everything again.
 * [capture] is asked for the current place when the screen is left or the app goes to the background.
 */
class SavedPlace<T : Any>(val restored: T?) {
    var capture: () -> T? = { restored }
}

@Composable
fun <T : Any> rememberSavedPlace(serializer: KSerializer<T>): SavedPlace<T> {
    val saver = remember(serializer) {
        Saver<SavedPlace<T>, ByteArray>(
            save = { place -> place.capture()?.let { PlaceCodec.encode(serializer, it) } },
            restore = { SavedPlace(PlaceCodec.decode(serializer, it)) },
        )
    }
    return rememberSaveable(saver = saver) { SavedPlace(null) }
}

/** Brings back a search query that only lives in a view model. */
@Composable
fun KeepSearchQuery(query: String?, onRestore: (String) -> Unit) {
    var saved by rememberSaveable { mutableStateOf(query) }
    var restored by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (query.isNullOrEmpty()) saved?.takeIf { it.isNotEmpty() }?.let(onRestore)
        restored = true
    }
    LaunchedEffect(query, restored) {
        if (restored) saved = query
    }
}

internal object PlaceCodec {
    /** Android crashes an app whose saved state gets near 1 MB, so a place that would take much of it is left out. */
    private const val MAX_SIZE = 64 * 1024

    fun <T : Any> encode(serializer: KSerializer<T>, value: T): ByteArray? = runCatching {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(ProtoBuf.encodeToByteArray(serializer, value)) }
        out.toByteArray().takeIf { it.size <= MAX_SIZE }
    }.getOrNull()

    fun <T : Any> decode(serializer: KSerializer<T>, bytes: ByteArray): T? = runCatching {
        val content = GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes() }
        ProtoBuf.decodeFromByteArray(serializer, content)
    }.getOrNull()
}
// KNS <--
