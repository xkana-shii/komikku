package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import kotlinx.serialization.protobuf.ProtoBuf
import okio.buffer
import okio.sink
import okio.source
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.lang.management.ManagementFactory
import java.nio.file.Path
import kotlin.io.path.readBytes

// KNS --> Reproducible local serialization baseline; run one scenario per test JVM.
class SyncSerializationBenchmarkTest {
    @TempDir lateinit var tempDir: Path

    private data class Scenario(val manga: Int, val chapters: Int, val reads: Int, val tracked: Int)

    private val scenarios = mapOf(
        "small" to Scenario(100, 5_000, 1_000, 85),
        "medium" to Scenario(1_000, 50_000, 9_000, 850),
        "large" to Scenario(5_000, 150_000, 30_000, 4_250),
        "target" to Scenario(20_362, 384_372, 70_405, 17_429),
        "stress" to Scenario(25_000, 500_000, 90_000, 21_250),
        "extended" to Scenario(50_000, 1_000_000, 180_000, 42_500),
    )

    @Test
    fun `measure whole-backup allocation and transport encoding`() {
        val name = System.getenv("SYNC_BENCHMARK_SCENARIO")
        assumeTrue(name != null, "Set SYNC_BENCHMARK_SCENARIO to run this opt-in benchmark")
        val scenario = scenarios[name] ?: error("Unknown benchmark scenario: $name")
        val heapPools = ManagementFactory.getMemoryPoolMXBeans().filter { it.type == java.lang.management.MemoryType.HEAP }
        heapPools.forEach { it.resetPeakUsage() }

        val preparationStarted = System.nanoTime()
        var chapterIndex = 0
        val manga = (0 until scenario.manga).map { mangaIndex ->
            val chapterCount = scenario.chapters / scenario.manga +
                if (mangaIndex < scenario.chapters % scenario.manga) 1 else 0
            val history = ArrayList<BackupHistory>()
            val chapters = (0 until chapterCount).map { localIndex ->
                val index = chapterIndex++
                val read = (index + 1L) * scenario.reads / scenario.chapters >
                    index.toLong() * scenario.reads / scenario.chapters
                val url = "/manga/$mangaIndex/chapter/$localIndex"
                if (read) history += BackupHistory(url = url, lastRead = 1_700_000_000L + index)
                BackupChapter(url = url, name = "Chapter $localIndex", read = read, version = 1)
            }
            BackupManga(
                source = 1,
                url = "/manga/$mangaIndex",
                title = "Synthetic title $mangaIndex",
                author = "Author ${mangaIndex % 100}",
                description = "Deterministic test description for entry $mangaIndex",
                genre = listOf("Genre ${mangaIndex % 12}", "Tag ${mangaIndex % 37}"),
                chapters = chapters,
                history = history,
                tracking = if (mangaIndex < scenario.tracked) {
                    listOf(BackupTracking(syncId = 1, mediaId = mangaIndex.toLong() + 1, title = "Tracked $mangaIndex"))
                } else {
                    emptyList()
                },
                categories = listOf((mangaIndex % 50 + 1).toLong()),
                customTitle = "Custom $mangaIndex",
                customInfoIncluded = true,
                version = 1,
            )
        }
        val backup = Backup(
            backupManga = manga,
            backupCategories = (1..50).map { BackupCategory(id = it.toLong(), name = "Category $it", order = it.toLong()) },
        )
        val preparationMs = (System.nanoTime() - preparationStarted) / 1_000_000

        val raw = tempDir.resolve("sync.pb")
        val rawStarted = System.nanoTime()
        raw.toFile().sink().buffer().use { BackupRequestBody(backup, ProtoBuf).writeTo(it) }
        val rawMs = (System.nanoTime() - rawStarted) / 1_000_000

        val compressed = tempDir.resolve("sync.pb.gz")
        val gzipStarted = System.nanoTime()
        compressed.toFile().sink().buffer().use { BackupRequestBody(backup, ProtoBuf, gzip = true).writeTo(it) }
        val gzipMs = (System.nanoTime() - gzipStarted) / 1_000_000

        val decoder = System.getenv("SYNC_BENCHMARK_DECODER") ?: "whole"
        val decodeStarted = System.nanoTime()
        val decoded = when (decoder) {
            "whole" -> ProtoBuf.decodeFromByteArray(Backup.serializer(), raw.readBytes())
            "stream" -> raw.toFile().source().buffer().use { decodeSyncBackup(it, ProtoBuf) }
            else -> error("Unknown decoder: $decoder")
        }
        val decodeMs = (System.nanoTime() - decodeStarted) / 1_000_000
        assertEquals(scenario.manga, decoded.backupManga.size)
        assertEquals(scenario.chapters, decoded.backupManga.sumOf { it.chapters.size })
        val peakHeapBytes = heapPools.sumOf { it.peakUsage.used }

        println(
            "SYNC_BENCHMARK scenario=$name decoder=$decoder manga=${scenario.manga} chapters=${scenario.chapters} " +
                "reads=${scenario.reads} tracked=${scenario.tracked} prepareMs=$preparationMs " +
                "rawMs=$rawMs gzipMs=$gzipMs decodeMs=$decodeMs rawBytes=${raw.toFile().length()} " +
                "gzipBytes=${compressed.toFile().length()} peakHeapBytes=$peakHeapBytes",
        )
    }
}
// KNS <--
