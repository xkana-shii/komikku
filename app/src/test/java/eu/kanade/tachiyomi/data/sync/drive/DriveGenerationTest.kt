// KNS -->
package eu.kanade.tachiyomi.data.sync.drive

import android.content.Context
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.sync.service.DriveReplacement
import eu.kanade.tachiyomi.data.sync.service.GoogleDriveSyncService
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkStatic
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import java.io.File

private const val LOCALIZE = "tachiyomi.core.common.i18n.LocalizeKt"

class DriveGenerationTest {
    private val prefs = SyncPreferences(InMemoryPreferenceStore())
    private val storage = FakeStorage()

    @BeforeEach
    fun setUp() {
        mockkStatic(LOCALIZE)
        every { any<Context>().stringResource(any()) } returns "text"
    }

    @AfterEach
    fun tearDown() = unmockkStatic(LOCALIZE)

    private fun service() = spyk(
        GoogleDriveSyncService(mockk(relaxed = true), Json, prefs, mockk(relaxed = true), mockk(relaxed = true)),
    ).also { coEvery { it.openVault() } returns DriveVault(storage, "main", ProtoBuf) }

    private fun driveHolds(seq: Long, generation: String): String {
        val content = File.createTempFile("main", ".proto").apply { deleteOnExit() }
        val properties = mapOf("seq" to "$seq", "generation" to generation, "restoredBy" to "Phone")
        val id = storage.list().firstOrNull()?.id
        return storage.upload(id, "main", content, properties).id
    }

    @Test
    fun `a device that synced before waits for the user when a copy was restored elsewhere`() = runTest {
        prefs.driveFileId.set(driveHolds(seq = 5, generation = "g"))
        prefs.driveSeq.set(3)
        prefs.lastSyncTimestamp.set(1)

        shouldThrow<IllegalStateException> { service().needsFullSync() }
        prefs.drivePendingGeneration.get() shouldBe "g"
        prefs.driveRestoredBy.get() shouldBe "Phone"

        prefs.driveApprovedGeneration.set("g")
        val approved = service()
        approved.needsFullSync()
        approved.replacement.shouldBeInstanceOf<DriveReplacement.UseRestored>()

        // Another restore since then needs a new answer
        driveHolds(seq = 6, generation = "h")
        shouldThrow<IllegalStateException> { service().needsFullSync() }
    }

    @Test
    fun `a device that never synced just joins`() = runTest {
        driveHolds(seq = 5, generation = "g")
        val service = service()
        service.needsFullSync()
        service.replacement shouldBe null
        prefs.driveGeneration.get() shouldBe "g"
    }

    @Test
    fun `a device ahead of the file starts over with it`() = runTest {
        prefs.driveFileId.set(driveHolds(seq = 2, generation = ""))
        prefs.driveSeq.set(9)
        prefs.drivePushedAt.set(100)
        service().needsFullSync()
        prefs.driveSeq.get() shouldBe 0
        prefs.drivePushedAt.get() shouldBe 0
        prefs.fullSyncRequested.get() shouldBe true
    }

    @Test
    fun `the copy the user picked is restored first`() = runTest {
        driveHolds(seq = 2, generation = "")
        prefs.driveCopyToRestore.set("7")
        val service = service()
        service.needsFullSync()
        service.replacement.shouldBeInstanceOf<DriveReplacement.RestoreCopy>().copyId shouldBe "7"
    }
}
// KNS <--
