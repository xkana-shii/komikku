package komikun.sync

import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.backup.BackupWriter
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import eu.kanade.tachiyomi.data.sync.applyForcePushVersions
import eu.kanade.tachiyomi.data.sync.preserveForcePushSections
import io.kotest.matchers.shouldBe
import komikun.hitomi.HitomiIdentity
import komikun.hitomi.coalesceHitomiBackupMangas
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.protobuf.ProtoBuf
import okio.buffer
import okio.sink
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import java.io.File

/**
 * Differential parity between the streaming force-push pipeline ([collectForcePushSections] +
 * [transformForcePushUpload] + [applyForcePushVersionsToCategories]) and the list helpers it
 * replaces (`preserveForcePushSections` + `applyForcePushVersions` in SyncDelta.kt), on the same
 * fixtures and settings.
 */
@Execution(ExecutionMode.CONCURRENT)
class ForcePushStagingTest {

    @TempDir
    lateinit var dir: File

    private val parser = ProtoBuf

    private val hitomiAll = HitomiIdentity.SOURCE_IDS.first()
    private val hitomiOld = HitomiIdentity.OLD_SOURCE_ID

    private val forceVersion = 100L
    private val forceModifiedAt = 200L
    private val forceFavoriteAt = 300L

    // ---------------------------------------------------------------- fixtures

    private fun legacyLocal() = BackupManga(
        source = hitomiOld,
        url = "/doujinshi/slug-123.html",
        title = "Legacy local",
        version = 5,
        lastModifiedAt = 10,
        chapters = listOf(
            chapter("/chapter/a", version = 3, lastModifiedAt = 7),
            chapter("/chapter/b", version = 500, lastModifiedAt = 50),
        ),
        customTitle = "Local override",
        customInfoIncluded = true,
    )

    private fun canonicalLocal() = BackupManga(
        source = hitomiAll,
        url = "https://hitomi.la/galleries/456.html",
        title = "Canonical local",
        version = 7,
        lastModifiedAt = 30,
        favoriteModifiedAt = 5_000L,
        chapters = listOf(chapter("/chapter/c", version = 9, lastModifiedAt = 30)),
    )

    private fun plainLocal() = BackupManga(
        source = 7,
        url = "/manga/7",
        title = "Plain local",
        version = 2,
        lastModifiedAt = 15,
    )

    private fun remoteForLegacy() = BackupManga(
        source = hitomiOld,
        url = "/doujinshi/slug-123.html",
        title = "Legacy remote",
        history = listOf(BackupHistory(url = "/m/1", lastRead = 10, readDuration = 60)),
        tracking = listOf(BackupTracking(syncId = 1, libraryId = 5, trackingUrl = "/track", title = "T")),
        categories = listOf(1L, 2L),
        customTitle = "Remote title",
        customArtist = "Remote artist",
        customAuthor = "Remote author",
        customThumbnailUrl = "https://remote/thumb",
        customDescription = "Remote description",
        customGenre = listOf("genre-a"),
        customStatus = 2,
        customInfoIncluded = true,
        chapters = listOf(chapter("/chapter/r", version = 4, lastModifiedAt = 8)),
    )

    private fun remoteForCanonical() = BackupManga(
        source = hitomiAll,
        url = "https://hitomi.la/galleries/456.html",
        title = "Canonical remote",
        history = listOf(BackupHistory(url = "/m/2", lastRead = 20)),
        tracking = listOf(BackupTracking(syncId = 2, libraryId = 6, trackingUrl = "/track2", title = "T2")),
        categories = listOf(3L),
        customTitle = "Canonical remote title",
        customStatus = 4,
        customInfoIncluded = false,
    )

    /** An unrelated remote entry: the plain local manga must not match it. */
    private fun remoteUnrelated() = BackupManga(
        source = 8,
        url = "/manga/8",
        title = "Unrelated remote",
        history = listOf(BackupHistory(url = "/m/9", lastRead = 30)),
        customTitle = "Unrelated custom",
    )

    private fun localFixtures() = listOf(legacyLocal(), canonicalLocal(), plainLocal())

    private fun rawRemoteFixtures() = listOf(remoteForLegacy(), remoteForCanonical(), remoteUnrelated())

    private val settingsFixtures = listOf(
        "all enabled" to SyncSettings(),
        "only history disabled" to SyncSettings(history = false),
        "only categories disabled" to SyncSettings(categories = false),
        "all disabled incl customInfo" to SyncSettings(
            categories = false,
            tracking = false,
            history = false,
            customInfo = false,
        ),
    )

    // ------------------------------------------------------------ parity tests

    @Test
    fun `streaming transform matches preserveForcePushSections plus applyForcePushVersions for every settings fixture`() =
        runTest {
            for ((label, settings) in settingsFixtures) {
                val local = localFixtures()
                val rawRemote = rawRemoteFixtures()
                val coalescedRemote = coalesceHitomiBackupMangas(rawRemote)
                val localStaged = stageFile(local, name = "local-$label.pb")
                val remoteStaged = stageFile(coalescedRemote, name = "remote-$label.pb")
                val localBytesBefore = localStaged.file.readBytes()
                val remoteBytesBefore = remoteStaged.file.readBytes()
                val localEncodedBefore = local.map(::encode)
                val remoteEncodedBefore = rawRemote.map(::encode)

                val preserved = collectForcePushSections(remoteStaged, settings)
                val staged = transformForcePushUpload(
                    local = localStaged,
                    destination = dir.resolve("out-$label.pb"),
                    protoBuf = parser,
                    preserved = preserved,
                    settings = settings,
                    forceVersion = forceVersion,
                    forceModifiedAt = forceModifiedAt,
                    forceFavoriteAt = forceFavoriteAt,
                    metadata = Backup(),
                )

                // Expected: preserve the disabled sections against the raw remote list, then
                // raise the forced versions — the order SyncManager uses.
                val expected = applyForcePushVersions(
                    backup = Backup(backupManga = preserveForcePushSections(local, rawRemote, settings)),
                    forceVersion = forceVersion,
                    forceModifiedAt = forceModifiedAt,
                    forceFavoriteAt = forceFavoriteAt,
                    bumpCategories = false,
                ).backupManga

                val actual = staged.entries().toList()
                actual.map(::encode) shouldBe expected.map(::encode)
                // Order follows the local list, with each identity normalized in place.
                actual.map { it.source to it.url } shouldBe
                    local.map { HitomiIdentity.normalizeIdentity(it.source, it.url) }
                staged.entryCount shouldBe local.size
                // Both staged inputs are read-only for the transform: bytes and objects untouched.
                assertArrayEquals(localBytesBefore, localStaged.file.readBytes())
                assertArrayEquals(remoteBytesBefore, remoteStaged.file.readBytes())
                local.map(::encode) shouldBe localEncodedBefore
                rawRemote.map(::encode) shouldBe remoteEncodedBefore

                staged.close()
                localStaged.close()
                remoteStaged.close()
            }
        }

    @Test
    fun `the streaming transform normalizes hitomi identities and preserves the legacy remote match`() = runTest {
        val local = listOf(legacyLocal())
        val remote = listOf(remoteForLegacy())
        val localStaged = stageFile(local, name = "match-local.pb")
        val remoteStaged = stageFile(coalesceHitomiBackupMangas(remote), name = "match-remote.pb")
        val settings = SyncSettings(history = false, customInfo = false)

        val preserved = collectForcePushSections(remoteStaged, settings)
        // The legacy local identity converges on the canonical remote key.
        preserved.keys shouldBe setOf(HitomiIdentity.normalizeIdentity(hitomiAll, "https://hitomi.la/galleries/123.html"))

        val staged = transformForcePushUpload(
            local = localStaged,
            destination = dir.resolve("match-out.pb"),
            protoBuf = parser,
            preserved = preserved,
            settings = settings,
            forceVersion = forceVersion,
            forceModifiedAt = forceModifiedAt,
            forceFavoriteAt = forceFavoriteAt,
            metadata = Backup(),
        )

        val uploaded = staged.entries().toList().single()
        uploaded.source shouldBe hitomiAll
        uploaded.url shouldBe "https://hitomi.la/galleries/123.html"
        uploaded.history shouldBe remote.single().history
        uploaded.customTitle shouldBe "Remote title"
        uploaded.customInfoIncluded shouldBe true
        // Enabled sections keep the local values.
        uploaded.title shouldBe "Legacy local"
        uploaded.chapters.map { it.url } shouldBe listOf("/chapter/a", "/chapter/b")

        staged.close()
        localStaged.close()
        remoteStaged.close()
    }

    // ------------------------------------------------------ collect semantics

    @Test
    fun `collectForcePushSections stores only the disabled fields`() {
        val remote = BackupManga(
            source = 1,
            url = "/m/1",
            history = listOf(BackupHistory(url = "/m/1/r1", lastRead = 5)),
            tracking = listOf(BackupTracking(syncId = 1, libraryId = 2)),
            categories = listOf(4L),
            customTitle = "Custom",
            customStatus = 3,
            customInfoIncluded = true,
        )
        val staged = stageFile(listOf(remote), name = "collect-store.pb")

        // Only history disabled: nothing else is collected.
        val historyOnly = collectForcePushSections(staged, SyncSettings(history = false)).getValue(1L to "/m/1")
        historyOnly.history shouldBe remote.history
        historyOnly.tracking shouldBe null
        historyOnly.categories shouldBe null
        historyOnly.customInfo shouldBe null

        // Only custom info disabled: the bundle carries the remote values and the marker.
        val customOnly = collectForcePushSections(staged, SyncSettings(customInfo = false)).getValue(1L to "/m/1")
        customOnly.history shouldBe null
        customOnly.tracking shouldBe null
        customOnly.categories shouldBe null
        customOnly.customInfo shouldBe PreservedForcePushSections.CustomInfo(
            customTitle = "Custom",
            customArtist = null,
            customAuthor = null,
            customThumbnailUrl = null,
            customDescription = null,
            customGenre = null,
            customStatus = 3,
            customInfoIncluded = true,
        )

        // Everything enabled: nothing is collected at all.
        collectForcePushSections(staged, SyncSettings()) shouldBe emptyMap()

        staged.close()
    }

    @Test
    fun `collectForcePushSections lets the last duplicate identity win`() {
        val first = BackupManga(
            source = hitomiOld,
            url = "/doujinshi/slug-7.html",
            history = listOf(BackupHistory(url = "/m/first", lastRead = 1)),
        )
        val second = BackupManga(
            source = hitomiAll,
            url = "https://hitomi.la/galleries/7.html",
            history = listOf(BackupHistory(url = "/m/second", lastRead = 2)),
        )
        val staged = stageFile(listOf(first, second), name = "collect-dup.pb")

        val sections = collectForcePushSections(staged, SyncSettings(history = false))
        sections.keys shouldBe setOf(hitomiAll to "https://hitomi.la/galleries/7.html")
        sections.getValue(hitomiAll to "https://hitomi.la/galleries/7.html").history shouldBe second.history

        staged.close()
    }

    // ---------------------------------------------------- transform mechanics

    @Test
    fun `an unmatched local entry keeps its values and still gets the forced versions`() = runTest {
        val local = listOf(plainLocal())
        val remote = listOf(remoteUnrelated())
        val localStaged = stageFile(local, name = "nomatch-local.pb")
        val remoteStaged = stageFile(remote, name = "nomatch-remote.pb")
        // Even with sections disabled the unrelated remote entry must not leak into the upload.
        val settings = SyncSettings(history = false, tracking = false, categories = false, customInfo = false)

        val preserved = collectForcePushSections(remoteStaged, settings)
        val staged = transformForcePushUpload(
            local = localStaged,
            destination = dir.resolve("nomatch-out.pb"),
            protoBuf = parser,
            preserved = preserved,
            settings = settings,
            forceVersion = forceVersion,
            forceModifiedAt = forceModifiedAt,
            forceFavoriteAt = forceFavoriteAt,
            metadata = Backup(),
        )

        val uploaded = staged.entries().toList().single()
        uploaded.source shouldBe 7L
        uploaded.url shouldBe "/manga/7"
        uploaded.title shouldBe "Plain local"
        uploaded.history shouldBe emptyList()
        uploaded.tracking shouldBe emptyList()
        uploaded.categories shouldBe emptyList()
        uploaded.customTitle shouldBe null
        uploaded.customInfoIncluded shouldBe null
        // The forced versions apply regardless.
        uploaded.version shouldBe forceVersion
        uploaded.lastModifiedAt shouldBe forceModifiedAt
        uploaded.favoriteModifiedAt shouldBe forceFavoriteAt

        staged.close()
        localStaged.close()
        remoteStaged.close()
    }

    @Test
    fun `transform raises manga and chapter versions exactly like applyForcePushVersions`() = runTest {
        val local = localFixtures()
        val localStaged = stageFile(local, name = "versions-local.pb")
        val emptyRemote = stageFile(emptyList(), name = "versions-remote.pb")

        val staged = transformForcePushUpload(
            local = localStaged,
            destination = dir.resolve("versions-out.pb"),
            protoBuf = parser,
            preserved = collectForcePushSections(emptyRemote, SyncSettings()),
            settings = SyncSettings(),
            forceVersion = forceVersion,
            forceModifiedAt = forceModifiedAt,
            forceFavoriteAt = forceFavoriteAt,
            metadata = Backup(),
        )

        val uploaded = staged.entries().toList()
        // The legacy entry: both chapters raised, the already-newer one untouched.
        uploaded[0].version shouldBe forceVersion
        uploaded[0].lastModifiedAt shouldBe forceModifiedAt
        // favoriteModifiedAt was null: maxOf(null ?: 0, forceFavoriteAt).
        uploaded[0].favoriteModifiedAt shouldBe forceFavoriteAt
        uploaded[0].chapters.map { it.version } shouldBe listOf(forceVersion, 500L)
        uploaded[0].chapters.map { it.lastModifiedAt } shouldBe listOf(forceModifiedAt, forceModifiedAt)
        // The canonical entry: an existing newer favorite time wins over the forced one.
        uploaded[1].favoriteModifiedAt shouldBe 5_000L

        staged.close()
        localStaged.close()
        emptyRemote.close()
    }

    @Test
    fun `an empty local library stages an empty entry stream and keeps the metadata`() = runTest {
        val metadata = Backup(backupCategories = listOf(BackupCategory(name = "Cat", order = 1)))
        val localStaged = stageFile(emptyList(), metadata = Backup(), name = "empty-local.pb")

        val staged = transformForcePushUpload(
            local = localStaged,
            destination = dir.resolve("empty-out.pb"),
            protoBuf = parser,
            preserved = emptyMap(),
            settings = SyncSettings(),
            forceVersion = forceVersion,
            forceModifiedAt = forceModifiedAt,
            forceFavoriteAt = forceFavoriteAt,
            metadata = metadata,
        )

        staged.entryCount shouldBe 0
        staged.entries().toList() shouldBe emptyList()
        staged.metadata.backupManga.isEmpty() shouldBe true
        staged.metadata.backupCategories shouldBe metadata.backupCategories
        assertArrayEquals(staged.metaBytes(parser), encode(metadata))

        staged.close()
        localStaged.close()
    }

    @Test
    fun `transform passes the metadata through unchanged and leaves the local file bytes alone`() = runTest {
        val local = listOf(legacyLocal())
        val metadata = Backup(
            backupManga = listOf(plainLocal()),
            backupCategories = listOf(BackupCategory(name = "Meta cat", order = 1, uid = 3)),
        )
        // StagedBackup rejects metadata with manga entries, so stage from the manga-free copy and
        // hand the transform the same copy; the transform must not rewrite any metadata field.
        val metadataForUpload = metadata.copy(backupManga = emptyList())
        val localStaged = stageFile(local, name = "meta-local.pb")
        val bytesBefore = localStaged.file.readBytes()

        val staged = transformForcePushUpload(
            local = localStaged,
            destination = dir.resolve("meta-out.pb"),
            protoBuf = parser,
            preserved = emptyMap(),
            settings = SyncSettings(),
            forceVersion = forceVersion,
            forceModifiedAt = forceModifiedAt,
            forceFavoriteAt = forceFavoriteAt,
            metadata = metadataForUpload,
        )

        assertArrayEquals(bytesBefore, localStaged.file.readBytes())
        staged.metadata shouldBe metadataForUpload
        // The wire output stays BackupWriter-compatible: entries followed by the metadata fields.
        assertArrayEquals(staged.metaBytes(parser), encode(metadataForUpload))

        staged.close()
        localStaged.close()
    }

    // ------------------------------------------------------- categories helper

    @Test
    fun `the categories helper mirrors applyForcePushVersions without mutating its input`() {
        val categories = listOf(
            BackupCategory(name = "Old", order = 0, id = 1, uid = 11, version = 3, lastModifiedAt = 10),
            BackupCategory(name = "New", order = 1, id = 2, uid = 12, version = 900, lastModifiedAt = 900),
        )
        val encodedBefore = categories.map(::encodeCategory)

        // Bumping: max version/lastModifiedAt per category, all other fields preserved.
        val bumped = applyForcePushVersionsToCategories(categories, forceVersion, forceModifiedAt, bumpCategories = true)
        bumped.map(::encodeCategory) shouldBe applyForcePushVersions(
            Backup(backupCategories = categories),
            forceVersion,
            forceModifiedAt,
            forceFavoriteAt,
            bumpCategories = true,
        ).backupCategories.map(::encodeCategory)
        bumped.map { it.version } shouldBe listOf(forceVersion, 900L)
        bumped.map { it.lastModifiedAt } shouldBe listOf(forceModifiedAt, 900L)
        bumped.map { it.uid to it.name } shouldBe categories.map { it.uid to it.name }

        // Not bumping: the very same list comes back, untouched.
        val untouched = applyForcePushVersionsToCategories(categories, forceVersion, forceModifiedAt, bumpCategories = false)
        assertSame(categories, untouched)

        categories.map(::encodeCategory) shouldBe encodedBefore
    }

    // ---------------------------------------------------------------- helpers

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

    private fun chapter(url: String, version: Long = 0, lastModifiedAt: Long = 0) =
        BackupChapter(url = url, name = url, version = version, lastModifiedAt = lastModifiedAt)

    private fun encode(backup: Backup) = parser.encodeToByteArray(Backup.serializer(), backup)

    private fun encode(manga: BackupManga) = parser.encodeToByteArray(BackupManga.serializer(), manga)

    private fun encodeCategory(category: BackupCategory) =
        parser.encodeToByteArray(BackupCategory.serializer(), category)
}
