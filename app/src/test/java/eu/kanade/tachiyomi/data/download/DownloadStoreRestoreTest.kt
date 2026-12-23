// KUN -->
package eu.kanade.tachiyomi.data.download

import android.content.Context
import android.content.SharedPreferences
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.source.online.HttpSource
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager

/**
 * Guards [DownloadStore]'s restore protocol: a DB read failure must keep the persisted queue for a
 * retry, and entries are only removed from SharedPreferences after the caller commits the restored
 * queue.
 */
class DownloadStoreRestoreTest {

    private val source = mockk<HttpSource>(relaxed = true)
    private val sourceManager = mockk<SourceManager>(relaxed = true)
    private val mangaRepository = mockk<MangaRepository>(relaxed = true)
    private val chapterRepository = mockk<ChapterRepository>(relaxed = true)
    private val preferences = FakeSharedPreferences()

    private val context = mockk<Context>(relaxed = true).also {
        every { it.getSharedPreferences(any<String>(), any()) } returns preferences
        every { it.applicationContext } returns it
    }

    private val store = DownloadStore(
        context = context,
        sourceManager = sourceManager,
        json = Json.Default,
        mangaRepository = mangaRepository,
        chapterRepository = chapterRepository,
    )

    /** A fresh process's store over the same persisted SharedPreferences data. */
    private fun freshStore() = DownloadStore(
        context = context,
        sourceManager = sourceManager,
        json = Json.Default,
        mangaRepository = mangaRepository,
        chapterRepository = chapterRepository,
    )

    private fun manga(id: Long = MANGA_ID) = Manga.create().copy(
        id = id,
        source = SOURCE_ID,
        ogTitle = "Manga $id",
    )

    private fun chapter(id: Long = CHAPTER_ID, mangaId: Long = MANGA_ID) = Chapter.create().copy(
        id = id,
        mangaId = mangaId,
        name = "Chapter $id",
        url = "https://example.org/$id",
    )

    private fun download(chapterId: Long = CHAPTER_ID, mangaId: Long = MANGA_ID) =
        Download(
            source = source,
            manga = manga(mangaId),
            chapter = chapter(chapterId, mangaId),
        )

    @Test
    fun `a transient database failure keeps the queued entry and a later restore resolves it`() = runBlocking<Unit> {
        coEvery { sourceManager.get(SOURCE_ID) } returns source
        coEvery { mangaRepository.getMangaByIdOrNull(MANGA_ID) } throws IllegalStateException("database is locked")
        val queued = download()
        store.addAll(listOf(queued))

        val failed = store.restore()

        failed.downloads.shouldBeEmpty()
        failed.unresolvedKeys shouldBe setOf(CHAPTER_ID.toString())
        failed.handledKeys.shouldBeEmpty()
        failed.hasUnresolved shouldBe true
        // The defect this catches: the old restore cleared the store after swallowing the DB error.
        preferences.all.keys shouldBe setOf(CHAPTER_ID.toString())

        coEvery { mangaRepository.getMangaByIdOrNull(MANGA_ID) } returns manga()
        coEvery { chapterRepository.getChapterById(CHAPTER_ID) } returns chapter()
        val retried = store.restore()

        retried.downloads.map { it.chapter.id } shouldBe listOf(CHAPTER_ID)
        retried.unresolvedKeys.shouldBeEmpty()
        retried.handledKeys shouldBe setOf(CHAPTER_ID.toString())
    }

    @Test
    fun `handled entries are only removed after the restored queue is committed`() = runBlocking<Unit> {
        coEvery { sourceManager.get(SOURCE_ID) } returns source
        coEvery { mangaRepository.getMangaByIdOrNull(MANGA_ID) } returns manga()
        coEvery { mangaRepository.getMangaByIdOrNull(GONE_MANGA_ID) } returns null
        coEvery { chapterRepository.getChapterById(CHAPTER_ID) } returns chapter()

        val queued = download()
        val gone = download(chapterId = GONE_CHAPTER_ID, mangaId = GONE_MANGA_ID)
        store.addAll(listOf(queued, gone))
        val keysBefore = preferences.all.keys

        val restored = store.restore()

        restored.downloads.map { it.chapter.id } shouldBe listOf(CHAPTER_ID)
        restored.handledKeys shouldBe setOf(CHAPTER_ID.toString(), GONE_CHAPTER_ID.toString())
        // Nothing was removed by restore itself.
        preferences.all.keys shouldBe keysBefore

        // The caller installed the downloads in the queue, then commits the restore.
        store.commitRestored(restored, keep = restored.downloads)

        // The missing row is gone; the installed download is kept/re-persisted.
        preferences.all.keys shouldBe setOf(CHAPTER_ID.toString())
        val afterCommit = store.restore()
        afterCommit.downloads.map { it.chapter.id } shouldBe listOf(CHAPTER_ID)
    }

    @Test
    fun `unresolved entries survive commit and are resolved by the next restore`() = runBlocking<Unit> {
        coEvery { sourceManager.get(SOURCE_ID) } returns source
        coEvery { mangaRepository.getMangaByIdOrNull(MANGA_ID) } returns manga()
        coEvery { mangaRepository.getMangaByIdOrNull(OTHER_MANGA_ID) } returns manga(OTHER_MANGA_ID)
        coEvery { chapterRepository.getChapterById(CHAPTER_ID) } returns chapter()
        coEvery { chapterRepository.getChapterById(OTHER_CHAPTER_ID) } throws IllegalStateException("ledger busy")

        val ok = download()
        val unresolved = download(chapterId = OTHER_CHAPTER_ID, mangaId = OTHER_MANGA_ID)
        store.addAll(listOf(ok, unresolved))

        val first = store.restore()

        first.downloads.map { it.chapter.id } shouldBe listOf(CHAPTER_ID)
        first.unresolvedKeys shouldBe setOf(OTHER_CHAPTER_ID.toString())
        first.handledKeys shouldBe setOf(CHAPTER_ID.toString())

        store.commitRestored(first, keep = first.downloads)

        // Both remain: the handled one because it is queued, the unresolved one because it must retry.
        preferences.all.keys shouldBe setOf(CHAPTER_ID.toString(), OTHER_CHAPTER_ID.toString())

        coEvery { chapterRepository.getChapterById(OTHER_CHAPTER_ID) } returns
            chapter(id = OTHER_CHAPTER_ID, mangaId = OTHER_MANGA_ID)
        val retried = store.restore()

        retried.downloads.map { it.chapter.id } shouldBe listOf(CHAPTER_ID, OTHER_CHAPTER_ID)
        retried.unresolvedKeys.shouldBeEmpty()
        retried.handledKeys shouldBe setOf(CHAPTER_ID.toString(), OTHER_CHAPTER_ID.toString())
    }

    @Test
    fun `a fresh store seeds its order counter from persisted entries on first write`() = runBlocking<Unit> {
        coEvery { sourceManager.get(SOURCE_ID) } returns source
        coEvery { mangaRepository.getMangaByIdOrNull(MANGA_ID) } returns manga()
        coEvery { chapterRepository.getChapterById(any()) } answers {
            chapter(id = firstArg<Long>())
        }

        // A previous process persisted these with orders 0 and 1.
        store.addAll(listOf(download(CHAPTER_ID), download(OTHER_CHAPTER_ID)))

        // Fresh store/process: no restore first, so only ensureCounterInitializedLocked can seed the
        // counter past the persisted max before writing the new chapter.
        val fresh = freshStore()
        fresh.addAll(listOf(download(NEW_CHAPTER_ID)))

        val restored = fresh.restore()
        restored.downloads.map { it.chapter.id } shouldBe
            listOf(CHAPTER_ID, OTHER_CHAPTER_ID, NEW_CHAPTER_ID)
    }

    @Test
    fun `restore on a fresh store seeds the counter for chapters queued after it`() = runBlocking<Unit> {
        coEvery { sourceManager.get(SOURCE_ID) } returns source
        coEvery { mangaRepository.getMangaByIdOrNull(MANGA_ID) } returns manga()
        coEvery { chapterRepository.getChapterById(any()) } answers {
            chapter(id = firstArg<Long>())
        }

        store.addAll(listOf(download(CHAPTER_ID), download(OTHER_CHAPTER_ID)))

        // Fresh process: restore reads orders 0 and 1 and must advance the counter to 2 before the
        // later addAll assigns the new chapter its order (no collision, no scramble on next restore).
        val fresh = freshStore()
        fresh.restore().downloads.map { it.chapter.id } shouldBe listOf(CHAPTER_ID, OTHER_CHAPTER_ID)
        fresh.addAll(listOf(download(NEW_CHAPTER_ID)))

        val restoredAgain = fresh.restore()
        restoredAgain.downloads.map { it.chapter.id } shouldBe
            listOf(CHAPTER_ID, OTHER_CHAPTER_ID, NEW_CHAPTER_ID)
    }

    @Test
    fun `replacing the live queue preserves unresolved entries and keeps the new queue order`() = runBlocking<Unit> {
        coEvery { sourceManager.get(SOURCE_ID) } returns source
        coEvery { mangaRepository.getMangaByIdOrNull(MANGA_ID) } returns manga()
        coEvery { mangaRepository.getMangaByIdOrNull(OTHER_MANGA_ID) } returns manga(OTHER_MANGA_ID)
        coEvery { chapterRepository.getChapterById(CHAPTER_ID) } returns chapter()
        coEvery { chapterRepository.getChapterById(NEW_CHAPTER_ID) } returns chapter(NEW_CHAPTER_ID)
        coEvery { chapterRepository.getChapterById(OTHER_CHAPTER_ID) } throws IllegalStateException("ledger busy")

        val ok = download()
        val unresolved = download(chapterId = OTHER_CHAPTER_ID, mangaId = OTHER_MANGA_ID)
        store.addAll(listOf(ok, unresolved))

        val first = store.restore()
        first.downloads.map { it.chapter.id } shouldBe listOf(CHAPTER_ID)
        first.unresolvedKeys shouldBe setOf(OTHER_CHAPTER_ID.toString())
        store.commitRestored(first, keep = first.downloads)

        // A queue update (reorder/add) replaces the live queue; the unresolved entry is not in
        // `previous`, so it must survive instead of being wiped by clear + addAll.
        val added = download(chapterId = NEW_CHAPTER_ID)
        store.replaceQueue(previous = listOf(ok), downloads = listOf(added, ok))

        preferences.all.keys shouldBe setOf(
            CHAPTER_ID.toString(),
            NEW_CHAPTER_ID.toString(),
            OTHER_CHAPTER_ID.toString(),
        )

        coEvery { chapterRepository.getChapterById(OTHER_CHAPTER_ID) } returns
            chapter(id = OTHER_CHAPTER_ID, mangaId = OTHER_MANGA_ID)
        val afterRetry = store.restore()

        // No loss, no duplicate, and the live queue's new order (added before ok) is preserved.
        afterRetry.downloads.map { it.chapter.id }.distinct() shouldBe
            listOf(OTHER_CHAPTER_ID, NEW_CHAPTER_ID, CHAPTER_ID)
        afterRetry.downloads.map { it.chapter.id } shouldBe
            listOf(OTHER_CHAPTER_ID, NEW_CHAPTER_ID, CHAPTER_ID)
        afterRetry.unresolvedKeys.shouldBeEmpty()
    }

    @Test
    fun `explicit clear still removes unresolved entries`() = runBlocking<Unit> {
        coEvery { sourceManager.get(SOURCE_ID) } returns source
        coEvery { mangaRepository.getMangaByIdOrNull(MANGA_ID) } throws IllegalStateException("database is locked")
        store.addAll(listOf(download()))

        store.restore().unresolvedKeys shouldBe setOf(CHAPTER_ID.toString())
        preferences.all.keys shouldBe setOf(CHAPTER_ID.toString())

        store.clear()

        preferences.all.keys.shouldBeEmpty()
    }

    private companion object {
        const val SOURCE_ID = 7L
        const val MANGA_ID = 1L
        const val GONE_MANGA_ID = 2L
        const val OTHER_MANGA_ID = 3L
        const val CHAPTER_ID = 11L
        const val GONE_CHAPTER_ID = 12L
        const val OTHER_CHAPTER_ID = 13L
        const val NEW_CHAPTER_ID = 14L
    }
}

internal class FakeSharedPreferences : SharedPreferences {
    private val values = linkedMapOf<String, Any>()

    override fun getAll(): MutableMap<String, *> = values.toMutableMap()

    override fun getString(key: String, defValue: String?): String? = values[key] as? String ?: defValue

    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
        (values[key] as? Set<String>)?.toMutableSet() ?: defValues

    override fun getInt(key: String, defValue: Int): Int = values[key] as? Int ?: defValue

    override fun getLong(key: String, defValue: Long): Long = values[key] as? Long ?: defValue

    override fun getFloat(key: String, defValue: Float): Float = values[key] as? Float ?: defValue

    override fun getBoolean(key: String, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue

    override fun contains(key: String): Boolean = values.containsKey(key)

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        override fun putString(key: String, value: String?): SharedPreferences.Editor = apply {
            if (value == null) values.remove(key) else values[key] = value
        }

        override fun putStringSet(key: String, value: MutableSet<String>?): SharedPreferences.Editor = apply {
            if (value == null) values.remove(key) else values[key] = value.toSet()
        }

        override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply { values[key] = value }

        override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply { values[key] = value }

        override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply { values[key] = value }

        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply { values[key] = value }

        override fun remove(key: String): SharedPreferences.Editor = apply { values.remove(key) }

        override fun clear(): SharedPreferences.Editor = apply { values.clear() }

        override fun commit(): Boolean = true

        override fun apply() = Unit
    }

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
}
// KUN <--
