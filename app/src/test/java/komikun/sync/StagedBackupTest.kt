package komikun.sync

import eu.kanade.tachiyomi.data.backup.BackupWriter
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import io.kotest.matchers.shouldBe
import komikun.hitomi.HitomiIdentity
import komikun.hitomi.coalesceHitomiBackupMangas
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.protobuf.ProtoBuf
import okio.Buffer
import okio.GzipSink
import okio.Sink
import okio.Source
import okio.Timeout
import okio.buffer
import okio.sink
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import java.io.File
import java.io.IOException

@Execution(ExecutionMode.CONCURRENT)
class StagedBackupTest {

    @TempDir
    lateinit var dir: File

    private val parser = ProtoBuf

    private val hitomiAll = HitomiIdentity.SOURCE_IDS.first()
    private val hitomiOld = HitomiIdentity.OLD_SOURCE_ID

    @Test
    fun `staged local matches the whole encode and reads back through BackupReader`() = runTest {
        val entries = listOf(
            manga(source = 1, url = "/manga/1", title = "First"),
            manga(source = 2, url = "/manga/2", title = "Second"),
        )
        val metadata = Backup(backupCategories = listOf(BackupCategory(name = "Cat", order = 1)))
        val destination = dir.resolve("staged.pb")

        val staged = StagedBackup.stageLocal(
            destination = destination,
            protoBuf = parser,
            entries = flowOf(*entries.toTypedArray()),
            since = null,
            coalesceHitomi = false,
        ) { _, _ -> metadata }

        assertArrayEquals(
            encode(Backup(backupManga = entries, backupCategories = metadata.backupCategories)),
            staged.file.readBytes(),
        )
        staged.entryCount shouldBe 2
        staged.metadata.backupManga.isEmpty() shouldBe true
        staged.metadata.backupCategories shouldBe metadata.backupCategories
        // BackupManga has identity equality, so compare the wire encodings.
        staged.entries().toList().map(::encode) shouldBe entries.map(::encode)
        assertArrayEquals(staged.metaBytes(parser), encode(metadata))

        val reread = StagedBackup.fromProtobufFile(staged.file, parser)
        reread.entryCount shouldBe 2
        reread.entries().toList().map(::encode) shouldBe entries.map(::encode)
        reread.close()
        staged.close()
    }

    @Test
    fun `entries stream one at a time instead of as a list`() = runTest {
        val entries = (1..10).map { manga(source = it.toLong(), url = "/manga/$it") }
        val staged = stageFile(entries)

        // Only the first two entries are consumed.
        val taken = staged.entries().take(2).toList()
        taken.map { it.url } shouldBe listOf("/manga/1", "/manga/2")

        // A consumer that fails mid-stream sees the exception, proving nothing was pre-collected.
        var seen = 0
        assertThrows<IllegalStateException> {
            staged.readEntries {
                seen++
                if (seen == 3) throw IllegalStateException("stop")
            }
        }
        seen shouldBe 3
        staged.close()
    }

    @Test
    fun `changedSince filters after Hitomi coalescing`() = runTest {
        val since = 100L
        val staleLegacy = hitomiManga(
            source = hitomiOld,
            url = "/doujinshi/slug-123.html",
            lastModifiedAt = 10L,
            chapters = listOf(chapter("/chapter/old", lastModifiedAt = 10L)),
        )
        val canonical = hitomiManga(
            source = hitomiAll,
            url = "https://hitomi.la/galleries/123.html",
            lastModifiedAt = 10L,
            chapters = listOf(chapter("/chapter/new", lastModifiedAt = 200L)),
        )
        val unrelated = manga(source = 1, url = "/manga/1", lastModifiedAt = 50L)
        val destination = dir.resolve("staged.pb")
        var capturedSourceIds: Set<Long>? = null
        var capturedCount: Int? = null

        val staged = StagedBackup.stageLocal(
            destination = destination,
            protoBuf = parser,
            entries = flowOf(staleLegacy, canonical, unrelated),
            since = since,
            coalesceHitomi = true,
        ) { sourceIds, entryCount ->
            capturedSourceIds = sourceIds
            capturedCount = entryCount
            Backup()
        }

        // The merged duplicate keeps the newer chapter, which alone keeps the entry past `since`;
        // the unrelated old entry is dropped. The merged entry takes the first occurrence's slot.
        val result = staged.entries().toList()
        result.size shouldBe 1
        result.single().source shouldBe hitomiAll
        result.single().url shouldBe "https://hitomi.la/galleries/123.html"
        result.single().chapters.map { it.url } shouldBe listOf("/chapter/new")
        capturedSourceIds shouldBe setOf(hitomiAll)
        capturedCount shouldBe 1
        staged.close()
    }

    @Test
    fun `Hitomi coalescing matches coalesceHitomiBackupMangas including order`() {
        val plainA = manga(source = 1, url = "/manga/a", title = "A")
        val plainB = manga(source = 2, url = "/manga/b", title = "B")
        val plainC = manga(source = 3, url = "/manga/c", title = "C")
        val legacy = hitomiManga(
            source = hitomiOld,
            url = "/doujinshi/slug-777.html",
            title = "Legacy",
            favorite = false,
            chapters = listOf(chapter("/chapter/legacy", lastModifiedAt = 5L)),
        )
        val canonical = hitomiManga(
            source = hitomiAll,
            url = "https://hitomi.la/galleries/777.html",
            title = "Canonical",
            chapters = listOf(chapter("/chapter/canonical", lastModifiedAt = 9L)),
        )
        // The duplicate pair is interrupted by non-duplicate entries: the merged entry must land
        // on the first occurrence's slot, exactly like coalesceHitomiBackupMangas.
        val input = listOf(plainA, legacy, plainB, canonical, plainC)
        val staged = stageFile(input, metadata = Backup(backupCategories = listOf(BackupCategory(name = "C"))))

        val coalesced = staged.coalesceTo(dir.resolve("coalesced.pb"), parser, completeChapterList = false)

        val expected = coalesceHitomiBackupMangas(input)
        expected.size shouldBe 4
        expected.map { it.title } shouldBe listOf("A", "Canonical", "B", "C")
        val actual = mutableListOf<BackupManga>()
        coalesced.readEntries { actual += it }
        actual.map(::encode) shouldBe expected.map(::encode)
        coalesced.entryCount shouldBe 4
        coalesced.close()
        staged.close()
    }

    @Test
    fun `stageLocal keeps the first occurrence position of a merged Hitomi group`() = runTest {
        val legacy = hitomiManga(
            source = hitomiOld,
            url = "/doujinshi/slug-42.html",
            title = "Legacy",
            chapters = listOf(chapter("/chapter/legacy", lastModifiedAt = 5L)),
        )
        val canonical = hitomiManga(
            source = hitomiAll,
            url = "https://hitomi.la/galleries/42.html",
            title = "Canonical",
            chapters = listOf(chapter("/chapter/canonical", lastModifiedAt = 9L)),
        )
        val plainB = manga(source = 2, url = "/manga/b", title = "B")
        val plainC = manga(source = 3, url = "/manga/c", title = "C")

        val staged = StagedBackup.stageLocal(
            destination = dir.resolve("staged-order.pb"),
            protoBuf = parser,
            entries = flowOf(legacy, plainB, canonical, plainC),
            since = null,
            coalesceHitomi = true,
        ) { _, _ -> Backup() }

        val expected = coalesceHitomiBackupMangas(listOf(legacy, plainB, canonical, plainC))
        expected.size shouldBe 3
        expected.map { it.title } shouldBe listOf("Canonical", "B", "C")
        val actual = staged.entries().toList()
        actual.map(::encode) shouldBe expected.map(::encode)
        staged.entryCount shouldBe 3
        staged.close()
    }

    @Test
    fun `coalesceTo canonicalizes internal duplicates and caps pathological groups`() {
        val duplicatedChapters = hitomiManga(
            source = hitomiAll,
            url = "https://hitomi.la/galleries/5.html",
            chapters = listOf(
                chapter("/chapter/x", lastModifiedAt = 1L),
                chapter("/chapter/x", lastModifiedAt = 2L),
            ),
        )
        val staged = stageFile(listOf(duplicatedChapters))

        val coalesced = staged.coalesceTo(dir.resolve("coalesced.pb"), parser, completeChapterList = false)
        val expected = coalesceHitomiBackupMangas(listOf(duplicatedChapters)).single()
        val actual = mutableListOf<BackupManga>()
        coalesced.readEntries { actual += it }
        actual.map(::encode) shouldBe listOf(encode(expected))
        coalesced.close()

        // Three copies of one identity exceed a group cap of two.
        val triple = listOf(
            hitomiManga(source = hitomiOld, url = "/doujinshi/a-9.html"),
            hitomiManga(source = hitomiAll, url = "https://hitomi.la/galleries/9.html"),
            hitomiManga(source = hitomiOld, url = "/doujinshi/b-9.html"),
        )
        val stagedTriple = stageFile(triple, name = "triple.pb")
        val capDestination = dir.resolve("triple-out.pb").apply { writeBytes(ByteArray(0)) }
        assertThrows<SyncLimitExceededException> {
            stagedTriple.coalesceTo(
                capDestination,
                parser,
                completeChapterList = false,
                limits = BackupLimits(maxDuplicateGroupEntries = 2),
            )
        }
        // The failed coalescing removed the pre-created empty destination and left no temp behind.
        capDestination.exists() shouldBe false
        dir.listFiles()!!.filter { it.name.endsWith(".tmp") }.size shouldBe 0
        staged.close()
        stagedTriple.close()
    }

    @Test
    fun `coalesceTo copies a Hitomi-free file raw`() = runTest {
        val entries = listOf(manga(source = 1, url = "/manga/1"), manga(source = 2, url = "/manga/2"))
        val staged = stageFile(entries)
        val original = staged.file.readBytes()

        val coalesced = staged.coalesceTo(dir.resolve("copy.pb"), parser, completeChapterList = false)

        assertArrayEquals(original, coalesced.file.readBytes())
        coalesced.entryCount shouldBe 2
        coalesced.entries().toList().map(::encode) shouldBe entries.map(::encode)
        coalesced.close()
        staged.close()
    }

    @Test
    fun `wire staging inflates gzip and copies plain, deleting the wire file`() = runTest {
        val backup = Backup(
            backupManga = listOf(manga(source = 1, url = "/manga/1"), manga(source = 2, url = "/manga/2")),
            backupCategories = listOf(BackupCategory(name = "Cat", order = 1)),
        )
        val plain = encode(backup)

        val plainWire = dir.resolve("wire-plain.pb").also { it.writeBytes(plain) }
        val plainStaged = StagedBackup.fromWireFile(plainWire, dir.resolve("out-plain.pb"), parser)
        assertArrayEquals(plain, plainStaged.file.readBytes())
        plainStaged.entryCount shouldBe 2
        plainWire.exists() shouldBe false
        plainStaged.close()

        val gzipWire = dir.resolve("wire-gzip.pb")
        gzipWire.sink().buffer().use { sink ->
            GzipSink(sink).buffer().use { gzip -> gzip.write(plain) }
        }
        val gzipStaged = StagedBackup.fromWireFile(gzipWire, dir.resolve("out-gzip.pb"), parser)
        assertArrayEquals(plain, gzipStaged.file.readBytes())
        gzipStaged.entryCount shouldBe 2
        gzipStaged.entries().toList().map(::encode) shouldBe backup.backupManga.map(::encode)
        gzipWire.exists() shouldBe false
        gzipStaged.close()

        // deleteWireFile = false keeps the source.
        val keptWire = dir.resolve("wire-kept.pb").also { it.writeBytes(plain) }
        val kept = StagedBackup.fromWireFile(keptWire, dir.resolve("out-kept.pb"), parser, deleteWireFile = false)
        keptWire.exists() shouldBe true
        kept.close()
    }

    @Test
    fun `wire limits reject oversized wire and expanded input`() {
        val backup = Backup(backupManga = listOf(manga(source = 1, url = "/manga/1")))
        val plain = encode(backup)

        val wire = dir.resolve("wire.pb").also { it.writeBytes(plain) }
        val wireFailure = assertThrows<SyncLimitExceededException> {
            StagedBackup.fromWireFile(wire, dir.resolve("a.pb"), parser, wireLimitBytes = 4)
        }
        // Limit failures are not payload-format failures: the exact type, not just a sibling.
        wireFailure::class shouldBe SyncLimitExceededException::class
        // A failed staging keeps the wire file and leaves no destination behind.
        wire.exists() shouldBe true
        dir.resolve("a.pb").exists() shouldBe false

        val gzipWire = dir.resolve("wire-gz.pb")
        gzipWire.sink().buffer().use { sink ->
            GzipSink(sink).buffer().use { gzip -> gzip.write(plain) }
        }
        val expandedFailure = assertThrows<SyncLimitExceededException> {
            StagedBackup.fromWireFile(gzipWire, dir.resolve("b.pb"), parser, expandedLimitBytes = 4)
        }
        // Limit failures are not payload-format failures: the exact type, not just a sibling.
        expandedFailure::class shouldBe SyncLimitExceededException::class
        gzipWire.exists() shouldBe true
        dir.resolve("b.pb").exists() shouldBe false
    }

    @Test
    fun `a corrupt gzip wire file throws InvalidStagedBackupException`() {
        // A valid gzip header followed by an invalid deflate block (block type 3 is reserved).
        val corrupt = dir.resolve("wire-corrupt.pb")
        corrupt.writeBytes(
            byteArrayOf(0x1f, 0x8b.toByte(), 0x08, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00) +
                byteArrayOf(0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0xff.toByte()),
        )
        assertThrows<InvalidStagedBackupException> {
            StagedBackup.fromWireFile(corrupt, dir.resolve("never-gz.pb"), parser)
        }
        // The corrupt payload is a format problem, not a limit problem, and the wire file survives.
        dir.resolve("never-gz.pb").exists() shouldBe false
        corrupt.exists() shouldBe true
    }

    @Test
    fun `a missing wire file fails with a plain IOException`() {
        val missing = dir.resolve("missing-wire.pb")
        val failure = assertThrows<IOException> {
            StagedBackup.fromWireFile(missing, dir.resolve("never-missing.pb"), parser)
        }
        // A missing input is not a payload-format problem.
        (failure !is InvalidStagedBackupException) shouldBe true
        dir.resolve("never-missing.pb").exists() shouldBe false
    }

    @Test
    fun `a sink write failure during gzip expansion propagates as a plain IOException`() {
        // The source supplies the expanded payload, as the production gzip source does; it is
        // large enough that the buffered sink emits complete segments during the copy, so the
        // failing sink is reached inside the helper's chunk write.
        val title = buildString { repeat(4000) { append("chapter-${it % 97} ") } }
        val plain = encode(Backup(backupManga = listOf(manga(source = 1, url = "/manga/1", title = title))))

        val failure = assertThrows<IOException> {
            StagedBackup.copyExpandedWire(Buffer().write(plain), failingSink().buffer(), isGzip = true)
        }
        // A write-side failure is not a payload-format failure.
        failure::class shouldBe IOException::class
    }

    @Test
    fun `plain copy propagates read and write failures unchanged`() {
        // Large enough that the plain path reaches the failing sink inside a chunk write.
        val plain = encode(
            Backup(backupManga = listOf(manga(source = 1, url = "/manga/1", title = "x".repeat(20000)))),
        )

        // Write side: the plain path fails as a plain IOException.
        val writeFailure = assertThrows<IOException> {
            StagedBackup.copyExpandedWire(Buffer().write(plain), failingSink().buffer(), isGzip = false)
        }
        writeFailure::class shouldBe IOException::class

        // Read side: a failing source propagates unchanged, without the gzip classification.
        val readFailure = assertThrows<IOException> {
            StagedBackup.copyExpandedWire(failingSource().buffer(), failingSink().buffer(), isGzip = false)
        }
        readFailure::class shouldBe IOException::class
    }

    @Test
    fun `entry and metadata limits are enforced on read and write`() {
        val entries = listOf(manga(source = 1, url = "/manga/1"))
        val staged = stageFile(entries)

        // Read side: the BackupReader caps surface through the staging layer's mapping of
        // BackupReaderLimitException as SyncLimitExceededException; the staging write side throws
        // the same type directly.
        assertThrows<SyncLimitExceededException> {
            StagedBackup.fromProtobufFile(staged.file, parser, limits = BackupLimits(maxEntryBytes = 4))
        }
        val metadataHeavy = stageFile(
            entries,
            metadata = Backup(backupCategories = listOf(BackupCategory(name = "A very long category name"))),
            name = "meta.pb",
        )
        assertThrows<SyncLimitExceededException> {
            StagedBackup.fromProtobufFile(metadataHeavy.file, parser, limits = BackupLimits(maxMetadataBytes = 4))
        }
        metadataHeavy.close()

        // Write side: staging rejects an oversized entry and oversized metadata.
        assertThrows<SyncLimitExceededException> {
            StagedBackup.stageBackup(
                Backup(backupManga = entries),
                dir.resolve("big-entry.pb"),
                parser,
                limits = BackupLimits(maxEntryBytes = 4),
            )
        }
        dir.resolve("big-entry.pb").exists() shouldBe false
        assertThrows<SyncLimitExceededException> {
            StagedBackup.stageBackup(
                Backup(backupCategories = listOf(BackupCategory(name = "A very long category name"))),
                dir.resolve("big-meta.pb"),
                parser,
                limits = BackupLimits(maxMetadataBytes = 4),
            )
        }
        dir.resolve("big-meta.pb").exists() shouldBe false
        staged.close()
    }

    @Test
    fun `empty backup stages as an empty file`() = runTest {
        val destination = dir.resolve("empty.pb")
        val staged = StagedBackup.stageLocal(
            destination = destination,
            protoBuf = parser,
            entries = flowOf(),
            since = null,
            coalesceHitomi = true,
        ) { _, _ -> Backup() }

        staged.file.length() shouldBe 0L
        staged.entryCount shouldBe 0
        staged.metadata.backupManga.isEmpty() shouldBe true
        staged.entries().toList() shouldBe emptyList()

        val reread = StagedBackup.fromProtobufFile(destination, parser)
        reread.entryCount shouldBe 0
        reread.close()
        staged.close()
    }

    @Test
    fun `malformed and truncated input throws InvalidStagedBackupException`() {
        val garbage = dir.resolve("garbage.pb").also { it.writeBytes(byteArrayOf(0x0F, 0x00, 0x01)) }
        assertThrows<InvalidStagedBackupException> { StagedBackup.fromProtobufFile(garbage, parser) }

        val backup = Backup(backupManga = listOf(manga(source = 1, url = "/manga/1")))
        val truncated = dir.resolve("truncated.pb").also {
            it.writeBytes(encode(backup).copyOf(encode(backup).size - 1))
        }
        assertThrows<InvalidStagedBackupException> { StagedBackup.fromProtobufFile(truncated, parser) }

        // Truncated gzip content: the gzip stream itself inflates fine, so the failure surfaces in
        // the scan as malformed protobuf. The wire file survives and no destination appears.
        val gzipWire = dir.resolve("wire-gz-truncated.pb")
        val plain = encode(backup)
        gzipWire.sink().buffer().use { sink ->
            GzipSink(sink).buffer().use { gzip -> gzip.write(plain.copyOf(plain.size - 3)) }
        }
        assertThrows<InvalidStagedBackupException> {
            StagedBackup.fromWireFile(gzipWire, dir.resolve("never.pb"), parser)
        }
        gzipWire.exists() shouldBe true
        dir.resolve("never.pb").exists() shouldBe false
    }

    @Test
    fun `the coalescing spill enforces the total cap early`() = runTest {
        val entries = (1..10).map { manga(source = it.toLong(), url = "/manga/$it") }
        val destination = dir.resolve("spill-cap.pb").apply { writeBytes(ByteArray(0)) }
        assertThrows<SyncLimitExceededException> {
            StagedBackup.stageLocal(
                destination = destination,
                protoBuf = parser,
                entries = flowOf(*entries.toTypedArray()),
                since = null,
                coalesceHitomi = true,
                limits = BackupLimits(maxTotalBytes = 64),
            ) { _, _ -> Backup() }
        }
        // The failed spill removed its scratch, the temp and the pre-created destination.
        destination.exists() shouldBe false
        dir.listFiles()!!.filter { it.name.endsWith(".tmp") || it.name.endsWith(".scratch") }.size shouldBe 0
    }

    @Test
    fun `metadataFor sees the source ids of the final kept entries`() = runTest {
        val since = 100L
        val kept = manga(source = 1, url = "/manga/1", lastModifiedAt = 200L)
        val dropped = manga(source = 1, url = "/manga/2", lastModifiedAt = 10L)
        val other = manga(source = 2, url = "/manga/3", lastModifiedAt = 200L)
        var capturedSourceIds: Set<Long>? = null
        var capturedCount: Int? = null

        val staged = StagedBackup.stageLocal(
            destination = dir.resolve("ids.pb"),
            protoBuf = parser,
            entries = flowOf(kept, dropped, other),
            since = since,
            coalesceHitomi = false,
        ) { sourceIds, entryCount ->
            capturedSourceIds = sourceIds
            capturedCount = entryCount
            Backup()
        }

        capturedSourceIds shouldBe setOf(1L, 2L)
        capturedCount shouldBe 2
        staged.entryCount shouldBe 2
        staged.close()
    }

    @Test
    fun `stageBackup and fromProtobufFile round-trip and close is idempotent`() {
        val backup = Backup(
            backupManga = listOf(manga(source = 1, url = "/manga/1"), manga(source = 2, url = "/manga/2")),
            backupCategories = listOf(BackupCategory(name = "Cat", order = 1)),
        )
        val destination = dir.resolve("staged.pb")

        val staged = StagedBackup.stageBackup(backup, destination, parser)

        assertArrayEquals(encode(backup), staged.file.readBytes())
        staged.entryCount shouldBe 2
        staged.metadata.backupManga.isEmpty() shouldBe true

        // An unowned staged backup survives close.
        val unowned = StagedBackup.fromProtobufFile(destination, parser, owned = false)
        unowned.close()
        destination.exists() shouldBe true
        unowned.entryCount shouldBe 2

        // close deletes an owned file and is idempotent.
        staged.close()
        staged.close()
        destination.exists() shouldBe false
    }

    @Test
    fun `copyTo streams the file and leaves the source alone`() {
        val entries = (1..20).map { manga(source = it.toLong(), url = "/manga/$it") }
        val staged = stageFile(entries)
        val original = staged.file.readBytes()
        val copy = dir.resolve("copy.pb")

        staged.copyTo(copy)

        assertArrayEquals(original, copy.readBytes())
        staged.file.exists() shouldBe true
        staged.close()
    }

    @Test
    fun `a failing staging leaves no destination behind`() = runTest {
        val destination = dir.resolve("doomed.pb")
        assertThrows<IllegalStateException> {
            StagedBackup.stageLocal(
                destination = destination,
                protoBuf = parser,
                entries = flowOf(manga(source = 1, url = "/manga/1")),
                since = null,
                coalesceHitomi = false,
            ) { _, _ -> throw IllegalStateException("metadata failed") }
        }
        destination.exists() shouldBe false
        // No scratch/temp files left in the directory.
        dir.listFiles()!!.forEach { leftover ->
            if (leftover.name.endsWith(".tmp") || leftover.name.endsWith(".scratch")) {
                throw AssertionError("leftover temp file: ${leftover.name}")
            }
        }
    }

    @Test
    fun `failure cleanup removes a pre-created destination and temp files`() = runTest {
        // An IllegalStateException from metadataFor with a pre-created (zero-length) destination.
        val iseDestination = dir.resolve("ise.pb").apply { writeBytes(ByteArray(0)) }
        assertThrows<IllegalStateException> {
            StagedBackup.stageLocal(
                destination = iseDestination,
                protoBuf = parser,
                entries = flowOf(manga(source = 1, url = "/manga/1")),
                since = null,
                coalesceHitomi = false,
            ) { _, _ -> throw IllegalStateException("metadata failed") }
        }

        // An OutOfMemoryError from the entry flow mid-spill of the coalescing path: the scratch
        // file, the temp and the pre-created destination must all go.
        val oomDestination = dir.resolve("oom.pb").apply { writeBytes(ByteArray(0)) }
        assertThrows<OutOfMemoryError> {
            StagedBackup.stageLocal(
                destination = oomDestination,
                protoBuf = parser,
                entries = flow {
                    emit(manga(source = 1, url = "/manga/1"))
                    throw OutOfMemoryError("oom")
                },
                since = null,
                coalesceHitomi = true,
            ) { _, _ -> Backup() }
        }

        // The directory holds nothing: no destination, no temp, no scratch.
        dir.listFiles()!!.map { it.name } shouldBe emptyList()
    }

    @Test
    fun `a failing copyTo leaves no temp or destination behind`() {
        val staged = stageFile(listOf(manga(source = 1, url = "/manga/1")))
        // Remove the staged file so the copy fails before the rename.
        staged.file.delete()
        val copy = dir.resolve("copy-fail.pb").apply { writeBytes(ByteArray(0)) }
        val failure = assertThrows<IOException> { staged.copyTo(copy) }
        // A disk/read failure is not a payload-format problem.
        (failure !is InvalidStagedBackupException) shouldBe true
        // The pre-created zero-length destination is removed and no temp remains.
        copy.exists() shouldBe false
        dir.listFiles()!!.filter { it.name.endsWith(".tmp") }.size shouldBe 0
    }

    @Test
    fun `coalescing with completeChapterList drops the lower-authority duplicate's chapters`() = runTest {
        val plain = manga(source = 1, url = "/manga/plain", title = "Plain")
        val stale = hitomiManga(
            source = hitomiOld,
            url = "/doujinshi/slug-55.html",
            title = "Stale",
            version = 1,
            lastModifiedAt = 50L,
            chapters = listOf(chapter("/chapter/stale", lastModifiedAt = 50L)),
        )
        val authoritative = hitomiManga(
            source = hitomiAll,
            url = "https://hitomi.la/galleries/55.html",
            title = "Authoritative",
            version = 2,
            lastModifiedAt = 100L,
            chapters = listOf(chapter("/chapter/new", lastModifiedAt = 100L)),
        )
        val input = listOf(plain, stale, authoritative)

        val expected = coalesceHitomiBackupMangas(input, completeChapterList = true)
        expected.size shouldBe 2
        // The merged entry keeps the authoritative chapters; the stale duplicate's chapter is a
        // tombstone on the server and must not be resurrected.
        expected.single { it.source == hitomiAll }.chapters.map { it.url } shouldBe listOf("/chapter/new")

        // coalesceTo parity with the authoritative flag, and the flag is what drops the chapter.
        val staged = stageFile(input, name = "complete-in.pb")
        val mergedChapterList = mutableListOf<BackupManga>()
        val complete = staged.coalesceTo(dir.resolve("complete-out.pb"), parser, completeChapterList = true)
        complete.readEntries { mergedChapterList += it }
        mergedChapterList.map(::encode) shouldBe expected.map(::encode)
        complete.entryCount shouldBe 2
        complete.close()
        val incomplete = staged.coalesceTo(dir.resolve("incomplete-out.pb"), parser, completeChapterList = false)
        val mergedChapters = incomplete.entries().toList().single { it.source == hitomiAll }
        mergedChapters.chapters.map { it.url } shouldBe listOf("/chapter/stale", "/chapter/new")
        incomplete.close()
        staged.close()

        // stageLocal honours the same flag.
        val localStaged = StagedBackup.stageLocal(
            destination = dir.resolve("complete-local.pb"),
            protoBuf = parser,
            entries = flowOf(*input.toTypedArray()),
            since = null,
            coalesceHitomi = true,
            completeChapterList = true,
        ) { _, _ -> Backup() }
        localStaged.entries().toList().map(::encode) shouldBe expected.map(::encode)
        localStaged.close()
    }

    private fun stageFile(
        entries: List<BackupManga>,
        metadata: Backup = Backup(),
        name: String = "staged.pb",
    ): StagedBackup {
        val file = dir.resolve(name)
        file.sink().buffer().use { sink ->
            val writer = BackupWriter(sink, parser)
            entries.forEach(writer::writeEntry)
            writer.writeMetadata(metadata)
        }
        return StagedBackup.fromProtobufFile(file, parser)
    }

    private fun encode(backup: Backup) = parser.encodeToByteArray(Backup.serializer(), backup)

    private fun encode(manga: BackupManga) = parser.encodeToByteArray(BackupManga.serializer(), manga)

    private fun manga(
        source: Long,
        url: String,
        title: String = url,
        lastModifiedAt: Long = 0L,
    ) = BackupManga(source = source, url = url, title = title, lastModifiedAt = lastModifiedAt)

    private fun hitomiManga(
        source: Long,
        url: String,
        title: String = url,
        lastModifiedAt: Long = 0L,
        favorite: Boolean = true,
        version: Long = 0,
        chapters: List<BackupChapter> = emptyList(),
    ) = BackupManga(
        source = source,
        url = url,
        title = title,
        lastModifiedAt = lastModifiedAt,
        favorite = favorite,
        version = version,
        chapters = chapters,
    )

    private fun chapter(url: String, lastModifiedAt: Long) =
        BackupChapter(url = url, name = url, lastModifiedAt = lastModifiedAt)

    /** An okio [Sink] whose every write fails, like a full disk. */
    private fun failingSink(): Sink = object : Sink {
        override fun write(source: Buffer, byteCount: Long) {
            throw IOException("disk full")
        }

        override fun timeout(): Timeout = Timeout.NONE

        override fun flush() {}

        override fun close() {}
    }

    /** An okio [Source] whose every read fails, like an unreadable device. */
    private fun failingSource(): Source = object : Source {
        override fun read(sink: Buffer, byteCount: Long): Long = throw IOException("read failed")

        override fun timeout(): Timeout = Timeout.NONE

        override fun close() {}
    }
}
