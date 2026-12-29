// KNS -->
package eu.kanade.tachiyomi.data.sync.drive

import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupDeletedItem
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.sync.ItemId
import eu.kanade.tachiyomi.data.sync.TOMBSTONE_CATEGORY
import eu.kanade.tachiyomi.data.sync.TOMBSTONE_CHAPTER
import eu.kanade.tachiyomi.data.sync.TOMBSTONE_HISTORY
import eu.kanade.tachiyomi.data.sync.TOMBSTONE_MANGA
import eu.kanade.tachiyomi.data.sync.TOMBSTONE_SAVED_SEARCH
import eu.kanade.tachiyomi.data.sync.appPreferenceItemId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import komikun.sync.StagedBackup
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream

private const val NOW = 1_700_000_000L
private const val READ_AT = 1_600_000_000L
private const val KEY = "1|/a"

class DriveSyncTest {
    @TempDir
    lateinit var dir: File

    private val storage = FakeStorage()
    private val vault by lazy { DriveVault(storage, "main", ProtoBuf, ::newFile) }

    private fun newFile(prefix: String): File = File.createTempFile(prefix, ".proto", dir)

    private fun stage(backup: Backup) = StagedBackup.stageBackup(backup, newFile("local"), ProtoBuf)

    private class Synced(val answer: Backup, val seq: Long, val sent: Map<ItemId, String>, val counts: DriveMergeCounts)

    private fun sync(
        backup: Backup,
        pending: List<BackupDeletedItem> = emptyList(),
        lastSeq: Long = 0,
        options: SyncSettings = SyncSettings(),
        changedSettings: Set<ItemId> = emptySet(),
        syncedSettings: Map<ItemId, String> = emptyMap(),
        compareAll: Boolean = false,
        generation: String = "",
        beforeUpload: () -> Unit = {},
    ): Synced = stage(backup).use { local ->
        val request = DriveSyncRequest(
            local,
            options,
            changedSettings,
            syncedSettings,
            pending,
            lastSeq,
            compareAll,
            deviceId = "device", generation = generation,
        )
        val result = DriveSync(vault, ProtoBuf, ::newFile, beforeUpload = beforeUpload).run(request)
        result.answer.use { Synced(it.whole(), result.seq, result.sentSettings, result.counts) }
    }

    private fun drive(): Backup = vault.download(vault.main()!!).use { it.whole() }

    private fun StagedBackup.whole() = metadata.copy(backupManga = buildList { readEntries { add(it) } })

    private fun manga(
        url: String = "/a",
        version: Long = 1,
        modifiedAt: Long = 100,
        title: String = "A",
        chapters: List<BackupChapter> = emptyList(),
        tracking: List<BackupTracking> = emptyList(),
        history: List<BackupHistory> = emptyList(),
        categories: List<Long> = emptyList(),
        favorite: Boolean = true,
    ) = BackupManga(source = 1, url = url).also {
        it.title = title
        it.version = version
        it.lastModifiedAt = modifiedAt
        it.chapters = chapters
        it.tracking = tracking
        it.history = history
        it.categories = categories
        it.favorite = favorite
    }

    private fun chapter(url: String, version: Long = 1, modifiedAt: Long = 100, read: Boolean = false) =
        BackupChapter(url = url, name = url, read = read, version = version, lastModifiedAt = modifiedAt)

    private fun library(vararg manga: BackupManga, categories: List<BackupCategory> = emptyList()) =
        Backup(backupManga = manga.toList(), backupCategories = categories)

    private fun category(name: String, uid: Long, order: Long, version: Long = 1, modifiedAt: Long = 100) =
        BackupCategory(name = name, uid = uid, order = order, version = version, lastModifiedAt = modifiedAt)

    @Test
    fun `a second device gets what it lacks and sends what it has`() {
        sync(library(manga("/a")))
        val second = sync(library(manga("/b")))
        second.answer.backupManga.map { it.url } shouldContainExactly listOf("/a")
        drive().backupManga.map { it.url } shouldContainExactlyInAnyOrder listOf("/a", "/b")
    }

    @Test
    fun `an unchanged library is not uploaded again`() {
        val seq = sync(library(manga())).seq
        val uploads = storage.uploads
        val again = sync(library(manga()), lastSeq = seq)
        storage.uploads shouldBe uploads
        again.seq shouldBe seq
        again.answer.backupManga.shouldBeEmpty()
        again.counts shouldBe DriveMergeCounts()
    }

    @Test
    fun `an entry missing from an upload stays`() {
        sync(library(manga("/a"), manga("/b")))
        sync(library(manga("/a")), lastSeq = 1)
        drive().backupManga shouldHaveSize 2
    }

    @Test
    fun `a removed entry stays removed on a device that still has it`() {
        sync(library(manga()))
        sync(library(manga("/b")), pending = listOf(BackupDeletedItem(TOMBSTONE_MANGA, KEY, at = 100)))
        val other = sync(library(manga()), lastSeq = 1)
        other.answer.deletions.single().let {
            it.kind shouldBe TOMBSTONE_MANGA
            it.key shouldBe KEY
            it.at shouldBe 101
        }
        drive().backupManga.map { it.url } shouldContainExactly listOf("/b")
    }

    @Test
    fun `a newer change brings a removed entry back`() {
        sync(library(manga()))
        sync(library(manga("/b")), pending = listOf(BackupDeletedItem(TOMBSTONE_MANGA, KEY, at = 100)))
        sync(library(manga(version = 2, modifiedAt = 200)), lastSeq = 1).answer.deletions.shouldBeEmpty()
        val drive = drive()
        drive.backupManga.map { it.url } shouldContainExactlyInAnyOrder listOf("/a", "/b")
        drive.deletions.shouldBeEmpty()
    }

    @Test
    fun `a removal loses to a change another device made after it`() {
        sync(library(manga(version = 2, modifiedAt = 200)))
        val result = sync(Backup(backupCategories = listOf(category("X", 1, 0))), pending = listOf(BackupDeletedItem(TOMBSTONE_MANGA, KEY, at = 100)))
        result.answer.backupManga.map { it.url } shouldContainExactly listOf("/a")
        drive().backupManga shouldHaveSize 1
    }

    @Test
    fun `a clock set ahead does not make a removal win over later changes`() {
        sync(library(manga(), manga("/b")))
        sync(library(manga("/b")), pending = listOf(BackupDeletedItem(TOMBSTONE_MANGA, KEY, at = NOW * 10)))
        storage.now = NOW + 60
        sync(library(manga(modifiedAt = NOW + 30)), lastSeq = 1)
        drive().backupManga.map { it.url } shouldContainExactlyInAnyOrder listOf("/a", "/b")
    }

    @Test
    fun `chapters are merged one by one`() {
        sync(library(manga(version = 2, chapters = listOf(chapter("1", version = 2, read = true), chapter("2")))))
        val other = sync(library(manga(chapters = listOf(chapter("1"), chapter("2", version = 3, read = true)))))
        val merged = drive().backupManga.single()
        merged.chapters.associate { it.url to it.read } shouldBe mapOf("1" to true, "2" to true)
        other.answer.backupManga.single().chapters.all { it.read } shouldBe true
    }

    @Test
    fun `removed chapters and reads stay removed`() {
        val full = manga(chapters = listOf(chapter("1"), chapter("2")), history = listOf(BackupHistory("1", READ_AT * 1000)))
        sync(library(full))
        sync(
            library(manga(chapters = listOf(chapter("1")))),
            pending = listOf(
                BackupDeletedItem(TOMBSTONE_CHAPTER, "$KEY\u001f2", at = 100),
                BackupDeletedItem(TOMBSTONE_HISTORY, "$KEY\u001f1", at = READ_AT + 5),
            ),
            lastSeq = 1,
        )
        val other = sync(library(full), lastSeq = 1)
        other.answer.deletions.map { it.kind } shouldContainExactlyInAnyOrder listOf(TOMBSTONE_CHAPTER, TOMBSTONE_HISTORY)
        drive().backupManga.single().let {
            it.chapters.map { chapter -> chapter.url } shouldContainExactly listOf("1")
            it.history.shouldBeEmpty()
        }
        // Reading it again afterwards counts
        sync(library(manga(chapters = listOf(chapter("1")), history = listOf(BackupHistory("1", (READ_AT + 60) * 1000)))), lastSeq = 2)
        drive().backupManga.single().history.single().lastRead shouldBe (READ_AT + 60) * 1000
    }

    @Test
    fun `an unlinked tracker stays unlinked until it is linked again`() {
        val tracked = manga(tracking = listOf(BackupTracking(syncId = 7, libraryId = 1)))
        sync(library(tracked))
        val pending = listOf(BackupDeletedItem(TOMBSTONE_TRACKING, "$KEY${TRACKER_KEY_SEPARATOR}7"))
        val unlinked = sync(library(manga(version = 2)), pending = pending, lastSeq = 1)
        drive().backupManga.single().tracking.shouldBeEmpty()

        val other = sync(library(tracked), lastSeq = 1)
        other.answer.deletions.single().kind shouldBe TOMBSTONE_TRACKING
        drive().backupManga.single().tracking.shouldBeEmpty()

        tracked.version = 3
        sync(library(tracked), lastSeq = unlinked.seq)
        drive().backupManga.single().tracking shouldHaveSize 1
    }

    @Test
    fun `the same category made on two devices becomes one and keeps its entries`() {
        sync(library(manga("/a", categories = listOf(0)), categories = listOf(category("Reading", 10, 0))))
        val local = listOf(category("Done", 21, 0), category("reading", 20, 1))
        sync(library(manga("/b", categories = listOf(1)), manga("/c", categories = listOf(0)), categories = local))
        val drive = drive()
        drive.backupCategories.map { it.uid } shouldContainExactlyInAnyOrder listOf(10, 21)
        val uidByOrder = drive.backupCategories.associate { it.order to it.uid }
        drive.backupManga.associate { it.url to it.categories.map(uidByOrder::get) } shouldBe
            mapOf("/a" to listOf(10L), "/b" to listOf(10L), "/c" to listOf(21L))
    }

    @Test
    fun `a removed category stays removed`() {
        val both = listOf(category("X", 1, 0), category("Y", 2, 1))
        sync(library(manga(categories = listOf(0, 1)), categories = both))
        sync(
            library(manga(categories = listOf(0)), categories = both.take(1)),
            pending = listOf(BackupDeletedItem(TOMBSTONE_CATEGORY, categoryKey(2))),
            lastSeq = 1,
        )
        val other = sync(library(manga(categories = listOf(0, 1)), categories = both), lastSeq = 1)
        other.answer.deletions.single().key shouldBe categoryKey(2)
        drive().backupCategories.map { it.uid } shouldContainExactly listOf(1)
        drive().backupManga.single().categories shouldContainExactly listOf(0)
    }

    @Test
    fun `details this app does not know survive every merge`() {
        val entry = ByteArrayOutputStream().apply {
            write(ProtoBuf.encodeToByteArray(BackupManga.serializer(), manga(chapters = emptyList())))
            val chapter = ProtoBuf.encodeToByteArray(BackupChapter.serializer(), chapter("1"))
            writeMessage(
                16,
                ByteArrayOutputStream().apply {
                    write(chapter)
                    writeLong(9999, 5)
                }.toByteArray(),
            )
            writeLong(9998, 6)
        }
        storage.put(
            "main",
            ByteArrayOutputStream().apply {
                writeMessage(1, entry.toByteArray())
                writeLong(9997, 7)
            }.toByteArray(),
        )

        sync(library(manga(version = 5, title = "New", chapters = listOf(chapter("1", version = 5, read = true)))))

        vault.download(vault.main()!!).use { staged ->
            var root = 0L
            scanBackupFile(staged.file, { bytes, _ ->
                val merged = RawMessage(bytes)
                merged.string(3) shouldBe "New"
                merged.long(9998) shouldBe 6
                RawMessage(merged.messages(16).single()).long(9999) shouldBe 5
            }, { number, raw -> if (number == 9997) root = RawMessage(raw).long(number) })
            root shouldBe 7
        }
    }

    @Test
    fun `a part this device does not sync is left as it is`() {
        sync(library(manga(tracking = listOf(BackupTracking(syncId = 7, libraryId = 1)), chapters = listOf(chapter("1")))))
        sync(library(manga(version = 5, title = "New")), options = SyncSettings(tracking = false, chapters = false))
        drive().backupManga.single().let {
            it.title shouldBe "New"
            it.tracking shouldHaveSize 1
            it.chapters shouldHaveSize 1
        }
    }

    @Test
    fun `an entry taken out of the library elsewhere is reported`() {
        sync(library(manga()))
        sync(library(manga(version = 2, favorite = false)), lastSeq = 1).counts.removed shouldBe 1
        sync(library(manga()), lastSeq = 1).answer.backupManga.single().favorite shouldBe false
    }

    @Test
    fun `only a setting changed here replaces the one in Drive`() {
        fun settings(theme: String, lang: String) = Backup(
            backupManga = listOf(manga()),
            backupPreferences = listOf(
                BackupPreference("theme", StringPreferenceValue(theme)),
                BackupPreference("lang", StringPreferenceValue(lang)),
            ),
        )
        sync(settings("dark", "en"))
        val result = sync(settings("light", "pt"), changedSettings = setOf(appPreferenceItemId("theme")))
        drive().backupPreferences.associate { it.key to (it.value as StringPreferenceValue).value } shouldBe
            mapOf("theme" to "light", "lang" to "en")
        result.answer.backupPreferences.map { it.key } shouldContainExactly listOf("lang")
    }

    @Test
    fun `a removed saved search stays removed`() {
        fun searches(vararg names: String) = Backup(
            backupManga = listOf(manga()),
            backupSavedSearches = names.map { BackupSavedSearch(name = it, source = 1) },
        )
        sync(searches("x", "y"))
        val removed = deletedDriveRows(
            driveRowsOf(searches("x", "y"), ProtoBuf),
            driveRowsOf(searches("x"), ProtoBuf),
            SyncSettings(),
        )
        removed.single().kind shouldBe TOMBSTONE_SAVED_SEARCH
        sync(searches("x"), pending = removed, lastSeq = 1)
        sync(searches("x", "y"), lastSeq = 1).answer.deletions.single().key shouldBe removed.single().key
        drive().backupSavedSearches.map { it.name } shouldContainExactly listOf("x")
    }

    @Test
    fun `a file changed during the merge is merged again`() {
        sync(library(manga("/a")))
        var raced = false
        sync(library(manga("/b")), beforeUpload = {
            if (!raced) {
                raced = true
                sync(library(manga("/c")))
            }
        })
        drive().backupManga.map { it.url } shouldContainExactlyInAnyOrder listOf("/a", "/b", "/c")
    }

    @Test
    fun `a file that keeps changing is left alone`() {
        sync(library(manga()))
        storage.onCopy = { storage.touchMain() }
        storage.now += 3600
        // Every attempt finds another version of the file
        storage.alwaysCopy = true
        shouldThrow<DriveBusyException> { sync(library(manga("/b"))) }
        drive().backupManga.map { it.url } shouldContainExactly listOf("/a")
    }

    @Test
    fun `a damaged file is refused and not overwritten`() {
        storage.put("main", byteArrayOf(0x0a, 0x7f, 1, 2))
        shouldThrow<DriveDamagedException> { sync(library(manga())) }
        storage.uploads shouldBe 0
    }

    @Test
    fun `an incomplete download is refused`() {
        sync(library(manga()))
        storage.truncateDownloads = true
        shouldThrow<IOException> { sync(library(manga("/b"))) }
        storage.uploads shouldBe 1
    }

    @Test
    fun `a failed listing is not taken for an empty Drive`() {
        sync(library(manga()))
        storage.failListing = true
        shouldThrow<IOException> { sync(library(manga("/b"))) }
        storage.uploads shouldBe 1
    }

    @Test
    fun `the last ten copies are kept`() {
        repeat(14) {
            storage.now += 3600
            sync(library(manga(version = it + 1L)), lastSeq = it.toLong())
        }
        vault.copies() shouldHaveSize 10
        vault.download(vault.copies().first()).use { copy -> copy.whole().backupManga.single().version shouldBe 13 }
        // Syncs close together share a copy
        sync(library(manga(version = 20)), lastSeq = 14)
        vault.download(vault.copies().first()).use { copy -> copy.whole().backupManga.single().version shouldBe 13 }
    }

    @Test
    fun `restoring a copy marks the file for the other devices`() {
        sync(library(manga("/a")))
        storage.now += 3600
        sync(library(manga("/b")), lastSeq = 1)
        val main = vault.main()
        vault.download(vault.copies().single()).use { vault.upload(main, it, main!!.seq + 1, "g", "device", "Phone") }
        drive().backupManga.map { it.url } shouldContainExactly listOf("/a")
        vault.main()!!.let {
            it.generation shouldBe "g"
            it.restoredBy shouldBe "Phone"
        }
        // The mark stays with later syncs
        sync(library(manga("/c")), lastSeq = 3, generation = "g")
        vault.main()!!.generation shouldBe "g"
    }

    @Test
    fun `a copy restored after the sync began is never merged into`() {
        sync(library(manga("/a")))
        val main = vault.main()
        vault.download(main!!).use { vault.upload(main, it, main.seq + 1, "g", "other", "Phone") }
        val uploads = storage.uploads
        shouldThrow<DriveBusyException> { sync(library(manga("/b")), lastSeq = 1) }
        storage.uploads shouldBe uploads
    }

    @Test
    fun `the log lists the newest first and each device once`() {
        val entry = DriveLogEntry(at = 1, deviceId = "a", deviceName = "A", added = 2)
        vault.record(DriveDevice("a", "A", lastSync = 1, seq = 1), entry)
        vault.record(DriveDevice("a", "A", lastSync = 2, seq = 2), entry.copy(at = 2))
        val records = vault.records()
        records.devices.single().seq shouldBe 2
        records.log.map { it.at } shouldContainExactly listOf(2, 1)
    }
}

internal class FakeStorage : DriveStorage {
    private class Stored(val name: String, val createdAt: Long, var content: ByteArray, var properties: Map<String, String>)

    private val files = LinkedHashMap<String, Stored>()
    private var nextId = 0

    override var now = NOW
    var uploads = 0
    var failListing = false
    var truncateDownloads = false
    var alwaysCopy = false
    var onCopy: () -> Unit = {}

    fun put(name: String, plain: ByteArray) {
        val gzipped = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(plain) } }.toByteArray()
        files["${nextId++}"] = Stored(name, nextId.toLong(), gzipped, emptyMap())
    }

    fun touchMain() {
        val main = files.values.first { it.name == "main" }
        main.properties += "seq" to "${main.properties.getValue("seq").toLong() + 1}"
    }

    override fun list(): List<DriveFile> {
        if (failListing) throw IOException("offline")
        return files.map { (id, file) ->
            val md5 = MessageDigest.getInstance("MD5").digest(file.content).joinToString("") { "%02x".format(it) }
            DriveFile(id, file.name, file.createdAt, now, file.content.size.toLong(), md5, file.properties)
        }
    }

    override fun download(id: String, target: File) {
        val content = files.getValue(id).content
        target.writeBytes(if (truncateDownloads) content.copyOf(content.size / 2) else content)
    }

    override fun upload(id: String?, name: String, content: File, properties: Map<String, String>): DriveFile {
        if (name == "main") uploads++
        val key = id ?: "${nextId++}"
        val existing = files[key]
        if (existing == null) {
            files[key] = Stored(name, nextId.toLong(), content.readBytes(), properties)
        } else {
            existing.content = content.readBytes()
            existing.properties += properties
        }
        return list().first { it.id == key }
    }

    override fun copy(id: String, name: String, properties: Map<String, String>) {
        files["${nextId++}"] = Stored(name, nextId.toLong(), files.getValue(id).content, properties)
        onCopy()
        if (alwaysCopy) now += 3600
    }

    override fun delete(id: String) {
        files.remove(id)
    }

    override fun saveVisible(folder: String, name: String, content: File, keep: (List<String>) -> Set<String>) = Unit
}
// KNS <--
