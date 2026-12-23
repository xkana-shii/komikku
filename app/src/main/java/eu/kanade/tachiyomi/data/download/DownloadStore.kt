package eu.kanade.tachiyomi.data.download

import android.content.Context
import androidx.core.content.edit
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager

/**
 * This class is used to persist active downloads across application restarts.
 */
@Inject
@SingleIn(AppScope::class)
class DownloadStore(
    context: Context,
    private val sourceManager: SourceManager,
    private val json: Json,
    // KUN -->
    // Repositories, not GetManga/GetChapter: those interactors swallow every exception as null,
    // which made a transient DB failure indistinguishable from a chapter that no longer exists.
    private val mangaRepository: MangaRepository,
    private val chapterRepository: ChapterRepository,
    // KUN <--
) {

    /**
     * Preference file where active downloads are stored.
     */
    private val preferences by lazy { context.getSharedPreferences("active_downloads", Context.MODE_PRIVATE) }

    /**
     * Counter used to keep the queue order.
     */
    private var counter = 0

    // KUN -->
    // Guards `counter` and the one-time seed from persisted entries. Restored entries keep the
    // previous process's order values, so new entries must start past the persisted maximum or
    // they would collide with restored entries on the next restore.
    private val counterLock = Any()
    private var counterInitialized = false
    // KUN <--

    /**
     * Adds a list of downloads to the store.
     *
     * @param downloads the list of downloads to add.
     */
    fun addAll(downloads: List<Download>) {
        preferences.edit {
            downloads.forEach { putString(getKey(it), serialize(it)) }
        }
    }

    /**
     * Removes a download from the store.
     *
     * @param download the download to remove.
     */
    fun remove(download: Download) {
        preferences.edit {
            remove(getKey(download))
        }
    }

    /**
     * Removes a list of downloads from the store.
     *
     * @param downloads the download to remove.
     */
    fun removeAll(downloads: List<Download>) {
        preferences.edit {
            downloads.forEach { remove(getKey(it)) }
        }
    }

    /**
     * Removes all the downloads from the store.
     */
    fun clear() {
        preferences.edit {
            clear()
        }
    }

    /**
     * Returns the preference's key for the given download.
     *
     * @param download the download.
     */
    private fun getKey(download: Download): String {
        return download.chapter.id.toString()
    }

    // KUN -->
    /**
     * Outcome of one [restore] pass. Entries are only removed from the preference store by
     * [commitRestored], once the caller installed [downloads] in the live queue.
     *
     * [handledKeys] are entries with a definitive outcome: they resolved to a [Download], or their
     * row/source is permanently gone (or the value is unreadable). [unresolvedKeys] could not be
     * resolved because a database read failed; they stay persisted for the next attempt.
     */
    data class RestoreResult(
        val downloads: List<Download>,
        val handledKeys: Set<String>,
        val unresolvedKeys: Set<String>,
    ) {
        val hasUnresolved: Boolean get() = unresolvedKeys.isNotEmpty()
    }

    /**
     * Returns the list of downloads to restore. It should be called in a background thread.
     *
     * Does not mutate the stored queue: the caller installs [RestoreResult.downloads] and then calls
     * [commitRestored]. A transient database failure leaves those entries in the store instead of
     * silently clearing the persisted queue.
     */
    suspend fun restore(): RestoreResult {
        val entries = preferences.all
            .mapNotNull { (key, value) -> (value as? String)?.let { key to it } }
            .map { (key, raw) -> key to deserialize(raw) }
            .sortedBy { (_, obj) -> obj?.order ?: Int.MAX_VALUE }

        // KUN -->
        // Seed the order counter past every persisted entry (including unresolved ones) so new
        // chapters queued after this restore sort after the restored queue and never reuse an order.
        val maxPersistedOrder = entries.mapNotNull { (_, obj) -> obj?.order }.maxOrNull()
        synchronized(counterLock) {
            counterInitialized = true
            if (maxPersistedOrder != null) {
                counter = maxOf(counter, maxPersistedOrder + 1)
            }
        }
        // KUN <--

        val downloads = mutableListOf<Download>()
        val handledKeys = mutableSetOf<String>()
        val unresolvedKeys = mutableSetOf<String>()
        val cachedManga = mutableMapOf<Long, Lookup<Manga>>()

        for ((key, obj) in entries) {
            if (obj == null) {
                // Unreadable legacy value: no longer representable, drop it.
                handledKeys += key
                continue
            }
            val manga = cachedManga.getOrPut(obj.mangaId) {
                lookupOrUnresolved("manga=${obj.mangaId} for chapter=${obj.chapterId}") {
                    mangaRepository.getMangaByIdOrNull(obj.mangaId)
                }
            }
            if (manga is Lookup.Failed) {
                unresolvedKeys += key
                continue
            }
            val foundManga = (manga as Lookup.Found).value
            if (foundManga == null) {
                handledKeys += key
                continue
            }
            val source = lookupOrUnresolved<HttpSource>("source=${foundManga.source} for chapter=${obj.chapterId}") {
                sourceManager.get(foundManga.source) as? HttpSource
            }
            if (source is Lookup.Failed) {
                unresolvedKeys += key
                continue
            }
            val foundSource = (source as Lookup.Found).value
            if (foundSource == null) {
                handledKeys += key
                continue
            }
            val chapter = lookupOrUnresolved("chapter=${obj.chapterId}") {
                chapterRepository.getChapterById(obj.chapterId)
            }
            if (chapter is Lookup.Failed) {
                unresolvedKeys += key
                continue
            }
            val foundChapter = (chapter as Lookup.Found).value
            if (foundChapter == null) {
                handledKeys += key
                continue
            }
            downloads += Download(foundSource, foundManga, foundChapter).also {
                it.persistedOrder = obj.order
            }
            handledKeys += key
        }

        return RestoreResult(downloads, handledKeys, unresolvedKeys)
    }

    /**
     * Removes the entries [restored] handled, once the caller installed [restored]'s downloads in
     * the live queue. Entries that are in [keep] (the installed/queued downloads) stay persisted in
     * their original place, preserving queue order; entries left unresolved by [restore] are never
     * touched, so a transient DB error cannot delete the persisted queue.
     *
     * Must be called only after the caller has installed [restored]'s downloads in its queue.
     */
    fun commitRestored(restored: RestoreResult, keep: List<Download>) {
        preferences.edit {
            val keepKeys = keep.mapTo(HashSet()) { getKey(it) }
            restored.handledKeys.filterNot { it in keepKeys }.forEach { remove(it) }
        }
    }

    /**
     * Replaces the persisted live queue with [downloads] in the given order, removing only the
     * entries that were in the live queue before ([previous]). Entries left unresolved by a failed
     * [restore] are not in [previous], so they stay persisted for a later restore instead of being
     * deleted by a queue reorder/edit. Explicit clear-all uses [clear].
     */
    fun replaceQueue(previous: List<Download>, downloads: List<Download>) {
        preferences.edit {
            previous.forEach { remove(getKey(it)) }
        }
        addAll(downloads)
    }

    private sealed interface Lookup<out T> {
        data class Found<T>(val value: T?) : Lookup<T>
        data class Failed(val what: String, val error: Exception) : Lookup<Nothing>
    }

    /**
     * Runs a repository/source read and separates "no row" (a null result) from a read failure: a
     * failure is returned as [Lookup.Failed] so the caller keeps the entry for retry, rather than
     * treating it like a deleted row. Cancellation is always rethrown.
     */
    private suspend inline fun <T> lookupOrUnresolved(what: String, block: suspend () -> T?): Lookup<T> {
        return try {
            Lookup.Found(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "DownloadStore: could not read $what; keeping queued entry for retry" }
            Lookup.Failed(what, e)
        }
    }
    // KUN <--

    // KUN -->
    /**
     * Converts a download to a string.
     *
     * @param download the download to serialize.
     */
    private fun serialize(download: Download): String {
        val order = nextOrder()
        // KUN -->
        // Keep the assigned order on the live object so a later restore merge can sort the live
        // queue against newly installed entries even when the preference snapshot raced it.
        download.persistedOrder = order
        // KUN <--
        val obj = DownloadObject(download.manga.id, download.chapter.id, order)
        return json.encodeToString(obj)
    }

    private fun nextOrder(): Int = synchronized(counterLock) {
        ensureCounterInitializedLocked()
        counter++
    }

    /**
     * On the first write, start past the persisted maximum too. A chapter can be queued while the
     * cold-start restore is still resolving, and assigning it order 0 would collide with a restored
     * entry's persisted order.
     */
    private fun ensureCounterInitializedLocked() {
        if (counterInitialized) return
        val maxPersistedOrder = preferences.all.values
            .asSequence()
            .mapNotNull { it as? String }
            .mapNotNull { deserialize(it)?.order }
            .maxOrNull()
        if (maxPersistedOrder != null) {
            counter = maxOf(counter, maxPersistedOrder + 1)
        }
        counterInitialized = true
    }
    // KUN <--

    /**
     * Restore a download from a string.
     *
     * @param string the download as string.
     */
    private fun deserialize(string: String): DownloadObject? {
        return try {
            json.decodeFromString<DownloadObject>(string)
        } catch (e: Exception) {
            null
        }
    }
}

/**
 * Class used for download serialization
 *
 * @param mangaId the id of the manga.
 * @param chapterId the id of the chapter.
 * @param order the order of the download in the queue.
 */
@Serializable
private data class DownloadObject(val mangaId: Long, val chapterId: Long, val order: Int)
