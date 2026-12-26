package eu.kanade.tachiyomi.ui.base.place

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Parcel
import eu.kanade.tachiyomi.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

// KNS -->
/**
 * Keeps a copy on disk of where the app was left: the saved state of the main screen and the open reader.
 *
 * Android keeps that state itself, but loses it with the task, e.g. when a phone's battery manager stops the app. The
 * copy is written when a screen goes to the background and deleted once it is used, shown again, or closed by the
 * user, so a normal start is never affected and a state that crashes the app is tried only once.
 *
 * All of it is only read back by the same build on the same system, as a parcel has no stable format.
 */
object PlaceStore {

    data class ReaderPlace(val mangaId: Long, val chapterId: Long, val page: Int)

    private const val MAX_SIZE = 1024 * 1024

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val lock = Any()

    // Outdates writes that are still queued when the place they hold is cleared or replaced
    private val versions = mutableMapOf<String, Int>()

    fun saveMain(context: Context, outState: Bundle) {
        // Only what the AndroidX saved state registry holds; the framework's own entries can't be stored
        val state = Bundle(outState)
        state.keySet().filterNot { it.startsWith("androidx.") }.forEach(state::remove)
        if (state.isEmpty) return
        val bytes = try {
            state.marshall()
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Can't keep the place on disk" }
            null
        }
        if (bytes == null || bytes.size > MAX_SIZE) {
            clear(context, MAIN)
        } else {
            write(context, MAIN) {
                it.writeInt(bytes.size)
                it.write(bytes)
            }
        }
    }

    fun takeMain(context: Context): Bundle? = take(context, MAIN) { input ->
        val bytes = ByteArray(input.readInt().also { require(it in 1..MAX_SIZE) })
        input.readFully(bytes)
        bytes.unmarshallBundle(context.classLoader)
    }

    fun clearMain(context: Context) = clear(context, MAIN)

    fun saveReader(context: Context, place: ReaderPlace) = write(context, READER) {
        it.writeLong(place.mangaId)
        it.writeLong(place.chapterId)
        it.writeInt(place.page)
    }

    fun takeReader(context: Context): ReaderPlace? = take(context, READER) {
        ReaderPlace(it.readLong(), it.readLong(), it.readInt())
    }

    fun clearReader(context: Context) = clear(context, READER)

    fun clearAll(context: Context) {
        clear(context, MAIN)
        clear(context, READER)
    }

    private fun write(context: Context, name: String, content: (DataOutputStream) -> Unit) {
        val file = file(context, name)
        val stamp = stamp(context)
        val version = synchronized(lock) { nextVersion(name) }
        scope.launch {
            synchronized(lock) {
                if (versions[name] != version) return@launch
                try {
                    val temp = File(file.path + ".tmp")
                    DataOutputStream(temp.outputStream().buffered()).use {
                        it.writeUTF(stamp)
                        content(it)
                    }
                    if (!temp.renameTo(file)) temp.delete()
                } catch (e: Exception) {
                    logcat(LogPriority.WARN, e) { "Can't keep the place on disk" }
                    file.delete()
                }
            }
        }
    }

    private fun <T : Any> take(context: Context, name: String, content: (DataInputStream) -> T?): T? {
        synchronized(lock) {
            nextVersion(name)
            val file = file(context, name)
            if (!file.exists()) return null
            return try {
                val bytes = file.readBytes()
                file.delete()
                DataInputStream(bytes.inputStream()).use { if (it.readUTF() == stamp(context)) content(it) else null }
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "Can't read the place kept on disk" }
                file.delete()
                null
            }
        }
    }

    private fun clear(context: Context, name: String) {
        synchronized(lock) {
            nextVersion(name)
            file(context, name).delete()
        }
    }

    private fun nextVersion(name: String): Int = ((versions[name] ?: 0) + 1).also { versions[name] = it }

    private fun file(context: Context, name: String) = File(context.noBackupFilesDir, name)

    private fun stamp(context: Context): String {
        val installed = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        return "${BuildConfig.VERSION_CODE}/${BuildConfig.COMMIT_SHA}/$installed/${Build.FINGERPRINT}"
    }

    private fun Bundle.marshall(): ByteArray {
        val parcel = Parcel.obtain()
        return try {
            parcel.writeBundle(this)
            parcel.marshall()
        } finally {
            parcel.recycle()
        }
    }

    private fun ByteArray.unmarshallBundle(classLoader: ClassLoader): Bundle? {
        val parcel = Parcel.obtain()
        return try {
            parcel.unmarshall(this, 0, size)
            parcel.setDataPosition(0)
            parcel.readBundle(classLoader)
        } finally {
            parcel.recycle()
        }
    }

    private const val MAIN = "place_main"
    private const val READER = "place_reader"
}
// KNS <--
