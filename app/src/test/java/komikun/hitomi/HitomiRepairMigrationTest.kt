// KUN -->
package komikun.hitomi

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import eu.kanade.domain.sync.SyncPreferences
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mihon.core.migration.Migration
import mihon.core.migration.MigrationContext
import mihon.core.migration.Migrator
import mihon.core.migration.migrations.HitomiRepairMigration
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.Preference
import tachiyomi.data.Database
import tachiyomi.data.DatabaseBindings
import tachiyomi.data.history.HistoryRepositoryImpl
import tachiyomi.data.source.SourceMigrationRepositoryImpl
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.history.repository.PendingHistoryDeletion
import tachiyomi.domain.source.repository.SourceMigrationRepository

/**
 * The repair migration must leave the app usable after a failed or partially applied Hitomi
 * cleanup: residual legacy/duplicate rows are canonicalised, residual old in-app (`6910`) rows are
 * folded into the first delegated source with the normal merge rules, and the sync version/timestamp
 * state is preserved. Ambiguous pre-fix Hitomi tombstones are cleared (manga/chapter preference
 * queues and untimed `pending_history_deletion` rows) while non-Hitomi/unreadable entries and
 * trustworthy timestamped history tombstones stay exactly as they are. Every step is idempotent.
 */
class HitomiRepairMigrationTest {

    private val hitomiA = HitomiIdentity.SOURCE_IDS.first()
    private val hitomiB = HitomiIdentity.SOURCE_IDS[2]
    private val oldHitomi = HitomiIdentity.OLD_SOURCE_ID

    @Test
    fun `repair canonicalises residual hitomi rows folds old id and keeps sync state idempotently`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(driver).await()
                driver.execute(null, "PRAGMA foreign_keys = ON", 0).await()
                // Seeding manga_category/manga_track with these triggers live would bump version;
                // the repair drops and recreates every sync trigger itself.
                driver.execute(null, "DROP TRIGGER IF EXISTS insert_manga_category_update_version", 0).await()
                driver.execute(null, "DROP TRIGGER IF EXISTS insert_manga_track_update_version", 0).await()

                seedResidualRows(driver)

                val database = DatabaseBindings.providesDatabase(driver)
                val repository = SourceMigrationRepositoryImpl(database, lazyOf(driver))
                val historyRepository = HistoryRepositoryImpl(database)
                val syncPreferences = SyncPreferences(InMemoryPreferenceStore())
                val migration = HitomiRepairMigration(
                    repository,
                    syncPreferences,
                    historyRepository,
                    InMemoryPreferenceStore(),
                )

                migration.invoke(MigrationContext(dryrun = false, previousVersion = 92)) shouldBe true

                // Gallery 111 under source A: the canonical favourite absorbed the legacy duplicate.
                driver.scalarLong("SELECT count(*) FROM manga WHERE id = 20") shouldBe 0L
                driver.scalarLong("SELECT count(*) FROM manga WHERE id = 10") shouldBe 1L
                driver.scalarLong("SELECT source_id FROM manga WHERE id = 10") shouldBe hitomiA
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 10") shouldBe canonical(111)
                driver.scalarLong("SELECT user_favorite_at FROM manga WHERE id = 10") shouldBe 1000L
                driver.scalarLong("SELECT favorite_modified_at FROM manga WHERE id = 10") shouldBe 500L
                driver.scalarString("SELECT user_notes FROM manga WHERE id = 10") shouldBe "keep note"
                driver.scalarLong("SELECT user_reader_flags FROM manga WHERE id = 10") shouldBe 4L
                driver.scalarLong("SELECT user_chapter_flags FROM manga WHERE id = 10") shouldBe 8L
                driver.scalarLong("SELECT state_cover_last_modified FROM manga WHERE id = 10") shouldBe 200L
                driver.scalarString("SELECT user_title FROM manga WHERE id = 10") shouldBe "Edited"
                driver.scalarString("SELECT remote_description FROM manga WHERE id = 10") shouldBe "Duplicate description"
                driver.scalarString("SELECT remote_cover FROM manga WHERE id = 10") shouldBe "https://keeper/cover"
                driver.scalarLong("SELECT version FROM manga WHERE id = 10") shouldBe 5L
                driver.scalarLong("SELECT last_modified_at FROM manga WHERE id = 10") shouldBe 200L

                // Children, history and merge data collide on the same canonical chapter URL.
                driver.scalarLong("SELECT count(*) FROM chapter WHERE manga_id = 10") shouldBe 2L
                driver.scalarLong("SELECT count(*) FROM chapter WHERE id = 101") shouldBe 0L
                driver.scalarLong("SELECT count(*) FROM chapter WHERE id = 102 AND manga_id = 10") shouldBe 1L
                driver.scalarLong("SELECT count(*) FROM history") shouldBe 2L
                driver.scalarLong("SELECT chapter_id FROM history WHERE id = 200") shouldBe 100L
                driver.scalarLong("SELECT read_at FROM history WHERE id = 200") shouldBe 2000L
                driver.scalarLong("SELECT read_duration FROM history WHERE id = 200") shouldBe 30L
                driver.scalarLong("SELECT manga_id FROM history WHERE id = 202") shouldBe 10L

                // Single legacy row moved; unparseable and colliding legacy forms behave per cleanup.
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 21") shouldBe canonical(112)
                driver.scalarLong("SELECT version FROM manga WHERE id = 21") shouldBe 4L
                driver.scalarLong("SELECT last_modified_at FROM manga WHERE id = 21") shouldBe 400L
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 22") shouldBe "/manga/not-a-number.html"
                driver.scalarLong("SELECT version FROM manga WHERE id = 22") shouldBe 3L
                driver.scalarLong("SELECT last_modified_at FROM manga WHERE id = 22") shouldBe 300L
                driver.scalarLong("SELECT count(*) FROM manga WHERE id = 24") shouldBe 0L
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 23") shouldBe canonical(114)
                driver.scalarLong("SELECT version FROM manga WHERE id = 23") shouldBe 6L
                driver.scalarLong("SELECT last_modified_at FROM manga WHERE id = 23") shouldBe 600L

                // Another Hitomi language source is canonicalised separately, never merged into A.
                driver.scalarLong("SELECT count(*) FROM manga WHERE id = 31") shouldBe 0L
                driver.scalarLong("SELECT source_id FROM manga WHERE id = 30") shouldBe hitomiB
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 30") shouldBe canonical(111)
                driver.scalarLong("SELECT version FROM manga WHERE id = 30") shouldBe 4L
                driver.scalarLong("SELECT last_modified_at FROM manga WHERE id = 30") shouldBe 200L
                driver.scalarLong("SELECT count(*) FROM manga WHERE remote_url = '${canonical(111)}'") shouldBe 2L

                // Residual old in-app rows are folded into the first delegated source with the 90f
                // merge rules: only the old favourite survives the gallery 116 collision.
                driver.scalarLong("SELECT count(*) FROM manga WHERE source_id = $oldHitomi") shouldBe 0L
                driver.scalarLong("SELECT count(*) FROM manga WHERE id = 10 AND source_id = $hitomiA") shouldBe 1L
                driver.scalarLong("SELECT count(*) FROM manga WHERE id = 42") shouldBe 0L
                driver.scalarLong("SELECT source_id FROM manga WHERE id = 41") shouldBe hitomiA
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 41") shouldBe canonical(116)
                driver.scalarLong("SELECT user_favorite_at FROM manga WHERE id = 41") shouldBe 3000L
                driver.scalarLong("SELECT favorite_modified_at FROM manga WHERE id = 41") shouldBe 700L
                driver.scalarString("SELECT user_notes FROM manga WHERE id = 41") shouldBe "old favorite"
                driver.scalarLong("SELECT user_reader_flags FROM manga WHERE id = 41") shouldBe 1L
                driver.scalarLong("SELECT user_chapter_flags FROM manga WHERE id = 41") shouldBe 2L
                driver.scalarLong("SELECT version FROM manga WHERE id = 41") shouldBe 6L
                driver.scalarLong("SELECT last_modified_at FROM manga WHERE id = 41") shouldBe 500L
                driver.scalarLong("SELECT source_id FROM manga WHERE id = 40") shouldBe hitomiA
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 40") shouldBe canonical(115)

                // Non-Hitomi rows stay untouched even when their URL looks like a Hitomi gallery.
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 50") shouldBe "/other/50"
                driver.scalarLong("SELECT version FROM manga WHERE id = 50") shouldBe 0L
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 51") shouldBe "/doujinshi/some-slug-111.html"

                // Trigger count is restored and version/timestamp state was preserved by the merge.
                driver.triggerCount() shouldBe 12L
                val snapshotAfterFirst = driver.repairSnapshot()
                // Advance the previous version as after a normal migration succeeds: the marker must
                // not turn this into a no-op, so the heavy canonicalise/fold path really re-executes
                // against the real database and leaves it idempotent (data and triggers unchanged).
                migration.invoke(MigrationContext(dryrun = false, previousVersion = 93)) shouldBe true
                driver.repairSnapshot() shouldBe snapshotAfterFirst
                driver.triggerCount() shouldBe 12L

                // Post-repair edits still stamp and bump through the recreated triggers.
                driver.execute(null, "UPDATE manga SET remote_description = 'edited later' WHERE id = 10", 0).await()
                ((driver.scalarLong("SELECT last_modified_at FROM manga WHERE id = 10") ?: 0) > 200L) shouldBe true
                driver.scalarLong("SELECT version FROM manga WHERE id = 10") shouldBe 6L
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `repair clears hitomi pending manga and chapter queues leaving non-hitomi and unreadable entries`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(driver).await()
                val database = DatabaseBindings.providesDatabase(driver)
                val repository = SourceMigrationRepositoryImpl(database, lazyOf(driver))
                val syncPreferences = SyncPreferences(InMemoryPreferenceStore())
                val historyRepository = HistoryRepositoryImpl(database)
                val preferenceStore = InMemoryPreferenceStore()

                val mangaKeys = setOf(
                    "$hitomiA|${canonical(111)}",
                    "@1700000000|$oldHitomi|/doujinshi/old-slug-111.html",
                    "$hitomiB|/imageset/slug-112.html",
                    "@1700000000|$hitomiA|${canonical(222)}",
                    "100|/other/50",
                    "@1700000000|100|/other/51",
                    "not-a-key",
                    "@nope|$hitomiA|${canonical(333)}",
                )
                val keptMangaKeys = setOf(
                    "100|/other/50",
                    "@1700000000|100|/other/51",
                    "not-a-key",
                    "@nope|$hitomiA|${canonical(333)}",
                )
                val chapterKeys = setOf(
                    "$hitomiA|${canonical(111)}\u001f/ch/1",
                    "@1700000000|$oldHitomi|/doujinshi/old-slug-111.html\u001f/ch/2",
                    "$hitomiB|/manga/slug-112.html\u001f/ch/3",
                    "100|/other/50\u001f/ch/4",
                    "@1700000000|100|/other/51\u001f/ch/5",
                    "garbage",
                    "@bad|$hitomiA|${canonical(333)}\u001f/ch/6",
                )
                val keptChapterKeys = setOf(
                    "100|/other/50\u001f/ch/4",
                    "@1700000000|100|/other/51\u001f/ch/5",
                    "garbage",
                    "@bad|$hitomiA|${canonical(333)}\u001f/ch/6",
                )
                syncPreferences.pendingDeletedMangaKeys.set(mangaKeys)
                syncPreferences.pendingDeletedChapterKeys.set(chapterKeys)

                val migration = HitomiRepairMigration(repository, syncPreferences, historyRepository, preferenceStore)
                migration.invoke(MigrationContext(dryrun = false, previousVersion = 92)) shouldBe true

                syncPreferences.pendingDeletedMangaKeys.get() shouldBe keptMangaKeys
                syncPreferences.pendingDeletedChapterKeys.get() shouldBe keptChapterKeys

                migration.invoke(MigrationContext(dryrun = false, previousVersion = 92)) shouldBe true
                syncPreferences.pendingDeletedMangaKeys.get() shouldBe keptMangaKeys
                syncPreferences.pendingDeletedChapterKeys.get() shouldBe keptChapterKeys
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `repair quarantine runs once and later reruns preserve post-fix hitomi tombstones`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(driver).await()
                val database = DatabaseBindings.providesDatabase(driver)
                val repository = SourceMigrationRepositoryImpl(database, lazyOf(driver))
                val store = InMemoryPreferenceStore()
                val syncPreferences = SyncPreferences(store)
                val historyRepository = HistoryRepositoryImpl(database)
                val migration = HitomiRepairMigration(
                    repository,
                    syncPreferences,
                    historyRepository,
                    InMemoryPreferenceStore(),
                )

                // Ambiguous queues a pre-fix build left behind.
                syncPreferences.pendingDeletedMangaKeys.set(
                    setOf("@1700000000|$hitomiA|${canonical(111)}"),
                )
                syncPreferences.pendingDeletedChapterKeys.set(
                    setOf("@1700000000|$hitomiA|${canonical(111)}\u001f/ch/1"),
                )

                migration.invoke(MigrationContext(dryrun = false, previousVersion = 92)) shouldBe true
                syncPreferences.pendingDeletedMangaKeys.get() shouldBe emptySet()
                syncPreferences.pendingDeletedChapterKeys.get() shouldBe emptySet()
                store.getBoolean(
                    Preference.appStateKey("sync_hitomi_pending_queue_quarantined"),
                    false,
                ).get() shouldBe true

                // Entries a fixed build queues after the first repair: raw+canonical Hitomi timed
                // pairs and a non-Hitomi row.
                val postFixMangaKeys = setOf(
                    "@1700000100|$oldHitomi|/doujinshi/slug-222.html",
                    "@1700000100|$hitomiA|${canonical(222)}",
                    "@1700000100|100|/other/50",
                )
                val postFixChapterKeys = setOf(
                    "@1700000100|$oldHitomi|/doujinshi/slug-222.html\u001f/ch/2",
                    "@1700000100|$hitomiA|${canonical(222)}\u001f/ch/2",
                    "@1700000100|100|/other/50\u001f/ch/3",
                )
                syncPreferences.pendingDeletedMangaKeys.set(postFixMangaKeys)
                syncPreferences.pendingDeletedChapterKeys.set(postFixChapterKeys)

                // 91f still failing: the repair migration runs again and must leave the new queue alone.
                migration.invoke(MigrationContext(dryrun = false, previousVersion = 92)) shouldBe true
                syncPreferences.pendingDeletedMangaKeys.get() shouldBe postFixMangaKeys
                syncPreferences.pendingDeletedChapterKeys.get() shouldBe postFixChapterKeys
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `repair fails when an untimed hitomi history tombstone cannot be cleared`() {
        runBlocking {
            val untimed = PendingHistoryDeletion(
                id = 1L,
                sourceId = hitomiA,
                mangaUrl = canonical(111),
                chapterUrl = "/c/1",
                removedAtMs = 0L,
            )
            val historyRepository = mockk<HistoryRepository>()
            coEvery {
                historyRepository.getPendingHistoryDeletions(limit = any(), afterId = any())
            } returns listOf(untimed)
            coEvery { historyRepository.clearPendingHistoryDeletion(any()) } returns Unit
            val migration = HitomiRepairMigration(
                sourceMigrationRepository = mockk<SourceMigrationRepository>(relaxed = true),
                syncPreferences = SyncPreferences(InMemoryPreferenceStore()),
                historyRepository = historyRepository,
                preferenceStore = InMemoryPreferenceStore(),
            )

            migration.invoke(MigrationContext(dryrun = false, previousVersion = 92)) shouldBe false
            coVerify { historyRepository.clearPendingHistoryDeletion(listOf(1L)) }
        }
    }

    @Test
    fun `repair drops untimed hitomi history tombstones and preserves timestamped and non-hitomi ones`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(driver).await()
                driver.execute(
                    null,
                    "INSERT INTO pending_history_deletion(id, source_id, manga_url, chapter_url, removed_at_ms) VALUES " +
                        "(1, $hitomiA, '${canonical(111)}', '/c/1', 0), " +
                        "(2, $hitomiA, '/doujinshi/some-slug-111.html', '/c/2', -5), " +
                        "(3, $oldHitomi, '${canonical(115)}', '/c/old', 0), " +
                        "(4, $hitomiA, '/doujinshi/some-slug-111.html', '/c/3', 300), " +
                        "(5, $oldHitomi, '/doujinshi/old-slug-115.html', '/c/timed', 60), " +
                        "(6, 100, '/doujinshi/some-slug-111.html', '/c/4', 0), " +
                        "(7, 100, '/other/50', '/c/5', 500)",
                    0,
                ).await()
                val database = DatabaseBindings.providesDatabase(driver)
                val repository = SourceMigrationRepositoryImpl(database, lazyOf(driver))
                val historyRepository = HistoryRepositoryImpl(database)
                val migration = HitomiRepairMigration(
                    repository,
                    SyncPreferences(InMemoryPreferenceStore()),
                    historyRepository,
                    InMemoryPreferenceStore(),
                )

                migration.invoke(MigrationContext(dryrun = false, previousVersion = 92)) shouldBe true

                // Untimed (removed_at_ms <= 0) Hitomi rows are gone; timestamped Hitomi rows are kept
                // byte-for-byte (no URL canonicalisation, no old-id fold) and non-Hitomi rows stay.
                driver.scalarLong("SELECT count(*) FROM pending_history_deletion") shouldBe 4L
                driver.pendingHistoryRows() shouldBe listOf(
                    "4|$hitomiA|/doujinshi/some-slug-111.html|/c/3|300",
                    "5|$oldHitomi|/doujinshi/old-slug-115.html|/c/timed|60",
                    "6|100|/doujinshi/some-slug-111.html|/c/4|0",
                    "7|100|/other/50|/c/5|500",
                )
                val snapshotAfterFirst = driver.pendingHistoryRows()

                // A new unsafe row appearing while the previous version is unchanged must be left
                // alone by the marker, and cleared once a normal migration advances the version and
                // the history cleanup really re-runs against the database.
                driver.execute(
                    null,
                    "INSERT INTO pending_history_deletion(id, source_id, manga_url, chapter_url, removed_at_ms) " +
                        "VALUES (8, $hitomiA, '${canonical(888)}', '/c/8', 0)",
                    0,
                ).await()
                val rowsWithNewUnsafe = driver.pendingHistoryRows()
                migration.invoke(MigrationContext(dryrun = false, previousVersion = 92)) shouldBe true
                driver.pendingHistoryRows() shouldBe rowsWithNewUnsafe
                migration.invoke(MigrationContext(dryrun = false, previousVersion = 93)) shouldBe true
                driver.pendingHistoryRows() shouldBe snapshotAfterFirst
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `repair skips heavy data work while the previous version repeats and reruns after it advances`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(driver).await()
                val database = DatabaseBindings.providesDatabase(driver)
                val repository = SourceMigrationRepositoryImpl(database, lazyOf(driver))
                val historyRepository = HistoryRepositoryImpl(database)
                val migration = HitomiRepairMigration(
                    repository,
                    SyncPreferences(InMemoryPreferenceStore()),
                    historyRepository,
                    InMemoryPreferenceStore(),
                )

                driver.insertManga(
                    id = 10, sourceId = hitomiA, url = "/doujinshi/some-slug-111.html",
                    favoriteAt = null, favoriteModifiedAt = null, notes = "",
                    readerFlags = 0, chapterFlags = 0, coverLastModified = 0,
                    lastModifiedAt = 100, version = 3, remoteCover = null,
                )
                migration.invoke(MigrationContext(dryrun = false, previousVersion = 91)) shouldBe true
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 10") shouldBe canonical(111)
                driver.scalarLong("SELECT version FROM manga WHERE id = 10") shouldBe 3L

                // Residual rows that appear while the same previous version keeps failing (a retry
                // against an earlier failing migration) must not trigger the heavy scans again.
                driver.insertManga(
                    id = 20, sourceId = hitomiA, url = "/imageset/slug-222.html",
                    favoriteAt = null, favoriteModifiedAt = null, notes = "",
                    readerFlags = 0, chapterFlags = 0, coverLastModified = 0,
                    lastModifiedAt = 200, version = 4, remoteCover = null,
                )
                driver.insertManga(
                    id = 21, sourceId = oldHitomi, url = "/doujinshi/old-slug-333.html",
                    favoriteAt = null, favoriteModifiedAt = null, notes = "",
                    readerFlags = 0, chapterFlags = 0, coverLastModified = 0,
                    lastModifiedAt = 300, version = 5, remoteCover = null,
                )
                migration.invoke(MigrationContext(dryrun = false, previousVersion = 91)) shouldBe true
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 20") shouldBe "/imageset/slug-222.html"
                driver.scalarLong("SELECT source_id FROM manga WHERE id = 21") shouldBe oldHitomi
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 21") shouldBe "/doujinshi/old-slug-333.html"

                // A normal migration succeeded and advanced the stored version: the next repair run
                // redoes both the canonicalisation and the old-source fold against the real DB.
                migration.invoke(MigrationContext(dryrun = false, previousVersion = 92)) shouldBe true
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 20") shouldBe canonical(222)
                driver.scalarLong("SELECT source_id FROM manga WHERE id = 21") shouldBe hitomiA
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 21") shouldBe canonical(333)
                driver.scalarLong("SELECT count(*) FROM manga WHERE source_id = $oldHitomi") shouldBe 0L
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `repair retries unsafe history cleanup after a swallowed failure without redoing heavy work`() {
        runBlocking {
            val untimed = PendingHistoryDeletion(
                id = 1L,
                sourceId = hitomiA,
                mangaUrl = canonical(111),
                chapterUrl = "/c/1",
                removedAtMs = 0L,
            )
            val sourceMigrationRepository = mockk<SourceMigrationRepository>(relaxed = true)
            val historyRepository = mockk<HistoryRepository>()
            var rowsPresent = true
            var clearSucceeds = false
            var clearCalls = 0
            coEvery {
                historyRepository.getPendingHistoryDeletions(limit = any(), afterId = any())
            } answers { if (rowsPresent) listOf(untimed) else emptyList() }
            coEvery { historyRepository.clearPendingHistoryDeletion(any()) } answers {
                clearCalls++
                if (clearSucceeds) rowsPresent = false
            }
            val store = InMemoryPreferenceStore()
            val syncPreferences = SyncPreferences(InMemoryPreferenceStore())

            val first = HitomiRepairMigration(sourceMigrationRepository, syncPreferences, historyRepository, store)
            first.invoke(MigrationContext(dryrun = false, previousVersion = 92)) shouldBe false
            clearCalls shouldBe 1
            store.getInt(
                Preference.appStateKey("migration_hitomi_repair_history_version"),
                -1,
            ).get() shouldBe -1

            // Retry on the next launch: the heavy data repair is already recorded for version 92,
            // only the failed history cleanup is attempted again and then its marker advances.
            clearSucceeds = true
            val retry = HitomiRepairMigration(sourceMigrationRepository, syncPreferences, historyRepository, store)
            retry.invoke(MigrationContext(dryrun = false, previousVersion = 92)) shouldBe true
            clearCalls shouldBe 2
            store.getInt(
                Preference.appStateKey("migration_hitomi_repair_history_version"),
                -1,
            ).get() shouldBe 92
            coVerify(exactly = 1) { sourceMigrationRepository.canonicalizeHitomiUrls() }
            coVerify(exactly = 1) {
                sourceMigrationRepository.migrateHitomiSource(
                    newId = any(),
                    oldId = any(),
                    rewritePendingHistory = any(),
                )
            }
        }
    }

    @Test
    fun `repair marker follows real migrator launch previousVersion and reruns after progress on the next launch`() =
        runBlocking<Unit> {
            val sourceMigrationRepository = mockk<SourceMigrationRepository>(relaxed = true)
            val historyRepository = mockk<HistoryRepository>()
            coEvery {
                historyRepository.getPendingHistoryDeletions(limit = any(), afterId = any())
            } returns emptyList()
            val store = InMemoryPreferenceStore()
            val migration = HitomiRepairMigration(
                sourceMigrationRepository,
                SyncPreferences(InMemoryPreferenceStore()),
                historyRepository,
                store,
            )
            var stored = 90
            var fail92 = true
            val migrations = listOf(
                object : Migration {
                    override val version: Float = 91f
                    override suspend fun invoke(migrationContext: MigrationContext): Boolean = true
                },
                object : Migration {
                    override val version: Float = 92f
                    override suspend fun invoke(migrationContext: MigrationContext): Boolean = !fail92
                },
                migration,
            )
            suspend fun launch(newValue: Int = 93): Boolean {
                Migrator.initialize(
                    old = stored,
                    new = newValue,
                    migrations = migrations,
                    onMigrationComplete = { stored = newValue },
                    onMigrationApplied = { version -> stored = version },
                )
                return Migrator.await()
            }
            try {
                // Launch 1: 91 succeeds, 92 fails; repair runs with the launch-start previousVersion
                // 90 (Migrator captures it once, not the persisted 91).
                launch() shouldBe false
                stored shouldBe 91
                coVerify(exactly = 1) { sourceMigrationRepository.canonicalizeHitomiUrls() }
                store.getInt(
                    Preference.appStateKey("migration_hitomi_repair_data_version"),
                    -1,
                ).get() shouldBe 90
                store.getInt(
                    Preference.appStateKey("migration_hitomi_repair_history_version"),
                    -1,
                ).get() shouldBe 90

                // Launch 2 starts from the stored 91: 92 succeeds and repair sees previousVersion
                // 91, so it reruns the heavy work once against the new state and advances markers.
                fail92 = false
                launch() shouldBe true
                withTimeout(2_000) { while (stored != 93) delay(5) }
                stored shouldBe 93
                coVerify(exactly = 2) { sourceMigrationRepository.canonicalizeHitomiUrls() }
                store.getInt(
                    Preference.appStateKey("migration_hitomi_repair_data_version"),
                    -1,
                ).get() shouldBe 91
                store.getInt(
                    Preference.appStateKey("migration_hitomi_repair_history_version"),
                    -1,
                ).get() shouldBe 91
            } finally {
                Migrator.release()
            }
        }

    private suspend fun seedResidualRows(driver: SqlDriver) {
        // Gallery 111 under source A: canonical favourite + legacy duplicate with children/history.
        driver.insertManga(
            id = 10, sourceId = hitomiA, url = canonical(111),
            favoriteAt = 1000, favoriteModifiedAt = 500, notes = "keep note",
            readerFlags = 0, chapterFlags = 0, coverLastModified = 100,
            lastModifiedAt = 100, version = 2, remoteCover = "https://keeper/cover",
        )
        driver.insertManga(
            id = 20, sourceId = hitomiA, url = "/doujinshi/some-slug-111.html",
            favoriteAt = null, favoriteModifiedAt = 300, notes = "old note",
            readerFlags = 4, chapterFlags = 8, coverLastModified = 200,
            lastModifiedAt = 200, version = 5, remoteCover = "https://drop/cover",
            userTitle = "Edited", remoteDescription = "Duplicate description",
        )
        driver.execute(
            null,
            "INSERT INTO chapter(id, manga_id, remote_url, remote_name, remote_scanlators, remote_volume, remote_number, remote_content_access, remote_stats, remote_has_music, remote_order, remote_memo, remote_language, remote_note, user_read, user_bookmark, user_last_page_read, state_date_fetch, last_modified_at, version, is_syncing) " +
                "VALUES " +
                "(100, 10, '/c/1', 'Keep name', '[]', '', '', 0, '{}', 0, 1, CAST('{}' AS BLOB), '', '', 0, 0, 0, 100, 10, 1, 0), " +
                "(101, 20, '/c/1', 'Drop name', '[]', '', '', 0, '{}', 0, 1, CAST('{}' AS BLOB), '', '', 0, 0, 0, 50, 20, 3, 0), " +
                "(102, 20, '/c/2', 'Chapter 2', '[]', '', '', 0, '{}', 0, 3, CAST('{}' AS BLOB), '', '', 1, 0, 2, 70, 30, 2, 0)",
            0,
        ).await()
        driver.execute(
            null,
            "INSERT INTO history(id, manga_id, chapter_id, read_at, read_duration) VALUES " +
                "(200, 10, 100, 1000, 10), (201, 20, 101, 2000, 20), (202, 20, 102, 3000, 30)",
            0,
        ).await()

        // Single legacy row, unparseable URL, and two colliding legacy forms.
        driver.insertManga(
            id = 21, sourceId = hitomiA, url = "/imageset/some-slug-112.html",
            favoriteAt = null, favoriteModifiedAt = null, notes = "",
            readerFlags = 0, chapterFlags = 0, coverLastModified = 300,
            lastModifiedAt = 400, version = 4, remoteCover = null,
        )
        driver.insertManga(
            id = 22, sourceId = hitomiA, url = "/manga/not-a-number.html",
            favoriteAt = null, favoriteModifiedAt = null, notes = "",
            readerFlags = 0, chapterFlags = 0, coverLastModified = 0,
            lastModifiedAt = 300, version = 3, remoteCover = null,
        )
        driver.insertManga(
            id = 23, sourceId = hitomiA, url = "/cg/slug-114.html",
            favoriteAt = null, favoriteModifiedAt = null, notes = "",
            readerFlags = 0, chapterFlags = 0, coverLastModified = 0,
            lastModifiedAt = 300, version = 3, remoteCover = null,
        )
        driver.insertManga(
            id = 24, sourceId = hitomiA, url = "https://www.hitomi.la/reader/slug-114.html?x=1#frag",
            favoriteAt = null, favoriteModifiedAt = null, notes = "",
            readerFlags = 0, chapterFlags = 0, coverLastModified = 0,
            lastModifiedAt = 600, version = 6, remoteCover = null,
        )

        // Same gallery under another Hitomi language source stays separate.
        driver.insertManga(
            id = 30, sourceId = hitomiB, url = canonical(111),
            favoriteAt = 2000, favoriteModifiedAt = 400, notes = "",
            readerFlags = 0, chapterFlags = 0, coverLastModified = 0,
            lastModifiedAt = 100, version = 2, remoteCover = null,
        )
        driver.insertManga(
            id = 31, sourceId = hitomiB, url = "/imageset/id-slug-111.html",
            favoriteAt = null, favoriteModifiedAt = null, notes = "",
            readerFlags = 0, chapterFlags = 0, coverLastModified = 0,
            lastModifiedAt = 200, version = 4, remoteCover = null,
        )

        // Residual old in-app source (6910) rows: one unique and one colliding with the first
        // delegated source, where the old favourite must survive the merge.
        driver.insertManga(
            id = 40, sourceId = oldHitomi, url = "/doujinshi/old-slug-115.html",
            favoriteAt = null, favoriteModifiedAt = null, notes = "",
            readerFlags = 0, chapterFlags = 0, coverLastModified = 0,
            lastModifiedAt = 0, version = 0, remoteCover = null,
        )
        driver.insertManga(
            id = 41, sourceId = oldHitomi, url = "/manga/old-slug-116.html",
            favoriteAt = 3000, favoriteModifiedAt = 700, notes = "old favorite",
            readerFlags = 1, chapterFlags = 2, coverLastModified = 100,
            lastModifiedAt = 500, version = 6, remoteCover = "https://old/cover",
        )
        driver.insertManga(
            id = 42, sourceId = hitomiA, url = canonical(116),
            favoriteAt = null, favoriteModifiedAt = null, notes = "",
            readerFlags = 8, chapterFlags = 4, coverLastModified = 300,
            lastModifiedAt = 200, version = 2, remoteCover = null,
        )

        // Non-Hitomi rows with and without a Hitomi-looking URL stay untouched.
        driver.insertManga(
            id = 50, sourceId = 100L, url = "/other/50",
            favoriteAt = null, favoriteModifiedAt = null, notes = "",
            readerFlags = 0, chapterFlags = 0, coverLastModified = 0,
            lastModifiedAt = 0, version = 0, remoteCover = null,
        )
        driver.insertManga(
            id = 51, sourceId = 100L, url = "/doujinshi/some-slug-111.html",
            favoriteAt = null, favoriteModifiedAt = null, notes = "",
            readerFlags = 0, chapterFlags = 0, coverLastModified = 0,
            lastModifiedAt = 0, version = 0, remoteCover = null,
        )
    }

    private suspend fun SqlDriver.insertManga(
        id: Long,
        sourceId: Long,
        url: String,
        favoriteAt: Long?,
        favoriteModifiedAt: Long?,
        notes: String,
        readerFlags: Long,
        chapterFlags: Long,
        coverLastModified: Long,
        lastModifiedAt: Long,
        version: Long,
        remoteCover: String?,
        userTitle: String? = null,
        remoteDescription: String? = null,
    ) {
        execute(
            null,
            """
            INSERT INTO manga(
                id, source_id, remote_url, remote_title, remote_description, remote_status,
                remote_update_strategy, remote_memo, remote_alt_titles, remote_external_links,
                remote_extra_info, remote_trackers, remote_stats, user_notes, user_reader_flags,
                user_chapter_flags, state_chapter_fetch_interval, state_initialized, remote_cover,
                state_cover_last_modified, last_modified_at, version, is_syncing,
                user_favorite_at, favorite_modified_at, user_title
            ) VALUES (
                $id, $sourceId, ${url.quote()}, 'Title', ${remoteDescription.sql()}, 0,
                0, CAST('{}' AS BLOB), '[]', '[]', '[]', '{}', '{}', ${notes.quote()}, $readerFlags,
                $chapterFlags, 0, 1, ${remoteCover.sql()}, $coverLastModified, $lastModifiedAt, $version, 0,
                ${favoriteAt ?: "NULL"}, ${favoriteModifiedAt ?: "NULL"}, ${userTitle.sql()}
            )
            """.trimIndent(),
            0,
        ).await()
    }

    private fun SqlDriver.repairSnapshot(): List<String> =
        scalarRow(
            "SELECT id, source_id, remote_url, version, last_modified_at, user_favorite_at, " +
                "favorite_modified_at, user_notes, user_reader_flags, user_chapter_flags, " +
                "state_cover_last_modified, user_title, remote_description, remote_cover " +
                "FROM manga ORDER BY id",
            14,
        ) + "|" + scalarRow(
            "SELECT id, manga_id, remote_url, last_modified_at, version FROM chapter ORDER BY id",
            5,
        ) + "|" + scalarRow(
            "SELECT id, manga_id, chapter_id, read_at, read_duration FROM history ORDER BY id",
            5,
        )

    private fun SqlDriver.pendingHistoryRows(): List<String> = scalarRow(
        "SELECT id, source_id, manga_url, chapter_url, removed_at_ms FROM pending_history_deletion ORDER BY id",
        5,
    )

    private fun SqlDriver.triggerCount(): Long =
        scalarLong(
            "SELECT count(*) FROM sqlite_master WHERE type = 'trigger' AND name IN (" +
                "'update_last_modified_at_mangas', 'update_last_favorited_at_mangas', " +
                "'update_manga_version', 'update_last_modified_at_chapters', " +
                "'update_chapter_and_manga_version', 'insert_manga_category_update_version', " +
                "'delete_manga_category_update_version', 'insert_manga_track_update_version', " +
                "'update_manga_track_update_version', 'delete_manga_track_update_version', " +
                "'insert_source_category_assignment_update_version', " +
                "'delete_source_category_assignment_update_version')",
        ) ?: 0L

    private fun SqlDriver.scalarLong(sql: String): Long? =
        executeQuery(
            null,
            sql,
            { cursor -> QueryResult.Value(if (cursor.next().value) cursor.getLong(0) else null) },
            0,
        ).value

    private fun SqlDriver.scalarString(sql: String): String? =
        executeQuery(
            null,
            sql,
            { cursor -> QueryResult.Value(if (cursor.next().value) cursor.getString(0) else null) },
            0,
        ).value

    private fun SqlDriver.scalarRow(sql: String, columns: Int): List<String> =
        executeQuery(
            null,
            sql,
            { cursor ->
                val rows = mutableListOf<String>()
                while (cursor.next().value) {
                    rows += (0 until columns).joinToString("|") { index ->
                        cursor.getString(index) ?: "NULL"
                    }
                }
                QueryResult.Value(rows)
            },
            0,
        ).value

    private fun String.quote(): String = "'" + replace("'", "''") + "'"

    private fun String?.sql(): String = this?.quote() ?: "NULL"

    private fun canonical(id: Long) = "https://hitomi.la/galleries/$id.html"
}
// KUN <--
