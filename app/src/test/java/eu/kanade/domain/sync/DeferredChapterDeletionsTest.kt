package eu.kanade.domain.sync

import eu.kanade.tachiyomi.data.sync.LiveTombstoneKey
import eu.kanade.tachiyomi.data.sync.PendingChapterDeletion
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.shouldBe
import komikun.hitomi.HitomiIdentity
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference
import kotlin.random.Random
import kotlin.time.measureTime

// KNS -->
/** The indexed queue a library update uses has to end up exactly like the one that is read through every time. */
class DeferredChapterDeletionsTest {

    private fun preferences(pending: Set<String> = emptySet()) = SyncPreferences(
        InMemoryPreferenceStore(
            sequenceOf(
                InMemoryPreference("sync_service", 1, 0),
                InMemoryPreference("__APP_STATE_sync_server_supports_v2", true, false),
                InMemoryPreference("__APP_STATE_sync_v2_probed_host", "https://sync.tachiyomi.org", ""),
                InMemoryPreference("__APP_STATE_sync_pending_deleted_chapter_keys", pending, emptySet<String>()),
            ),
        ),
    )

    private val hitomi = HitomiIdentity.SOURCE_IDS.first()

    /** Few enough keys that deletions, re-additions and Hitomi aliases keep meeting each other. */
    private fun Random.key(): String = when (nextInt(3)) {
        0 -> "${HitomiIdentity.OLD_SOURCE_ID}|/manga/slug-${nextInt(8)}.html\u001f/c${nextInt(3)}"
        1 -> "$hitomi|https://hitomi.la/galleries/${nextInt(8)}.html\u001f/c${nextInt(3)}"
        else -> "1|/m${nextInt(8)}\u001f/c${nextInt(3)}"
    }

    private fun SyncPreferences.run(seed: Int) {
        val random = Random(seed)
        repeat(200) {
            when (random.nextInt(8)) {
                in 0..3 -> rememberDeletedChapters(
                    List(random.nextInt(1, 4)) {
                        PendingChapterDeletion(random.key(), random.nextLong(0, 50).takeIf { it > 0 })
                    },
                )
                in 4..5 -> cancelDeletedChaptersForNewerRows(
                    List(random.nextInt(1, 4)) { LiveTombstoneKey(random.key(), random.nextLong(0, 50)) },
                )
                6 -> cancelDeletedChapters(listOf(random.key()))
                else -> forgetDeletedChapters(listOf(random.key()))
            }
        }
    }

    @Test
    fun `the queue ends up the same with and without deferring`() = runBlocking<Unit> {
        repeat(200) { seed ->
            val start = setOf("garbage", "@5|1|/m1\u001f/c1", "1|/m1\u001f/c1")
            val plain = preferences(start).apply { run(seed) }
            val deferred = preferences(start)
            deferred.deferLibraryUpdateWrites { deferred.run(seed) }

            deferred.pendingDeletedChapterKeys.get() shouldBe plain.pendingDeletedChapterKeys.get()
        }
    }

    @Test
    fun `a sync during the update sees and settles deletions that are not saved yet`() = runBlocking<Unit> {
        val prefs = preferences()
        prefs.deferLibraryUpdateWrites {
            prefs.rememberDeletedChapters(listOf(PendingChapterDeletion("1|/m\u001f/a", 5)))
            prefs.rememberDeletedChapters(listOf(PendingChapterDeletion("1|/m\u001f/b", 6)))
            prefs.pendingChapterDeletions().size shouldBe 2
            prefs.forgetDeletedChapters(listOf("1|/m\u001f/a"))
            prefs.rememberDeletedChapters(listOf(PendingChapterDeletion("1|/m\u001f/b", 9)))
        }

        prefs.pendingDeletedChapterKeys.get() shouldBe setOf("@9|1|/m\u001f/b")
    }

    @Test
    fun `a long queue is not read through for every entry`() = runBlocking<Unit> {
        val queue = (0 until 30_000).mapTo(HashSet()) { "@100|1|/manga/some-title-$it\u001f/chapter/$it" }
        fun SyncPreferences.update() = repeat(100) {
            rememberDeletedChapters(listOf(PendingChapterDeletion("2|/m$it\u001f/c", 100)))
            cancelDeletedChaptersForNewerRows(listOf(LiveTombstoneKey("3|/m$it\u001f/c", 200)))
        }

        val plain = preferences(queue)
        val deferred = preferences(queue)
        val before = measureTime { plain.update() }
        val after = measureTime { deferred.deferLibraryUpdateWrites { deferred.update() } }
        println("100 changed entries, 30000 queued deletions: $before before, $after after")

        deferred.pendingDeletedChapterKeys.get() shouldBe plain.pendingDeletedChapterKeys.get()
        after.inWholeMilliseconds shouldBeLessThan before.inWholeMilliseconds
    }
}
// KNS <--
