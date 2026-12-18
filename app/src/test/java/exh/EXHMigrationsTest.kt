// KUN -->
package exh

import eu.kanade.tachiyomi.data.backup.models.BackupFeed
import eu.kanade.tachiyomi.data.backup.models.BackupMergedEntry
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.source.online.all.Hitomi
import exh.source.HITOMI_OLD_ID
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.Manga

/**
 * A restore from a build that predates the delegated sources has to move the old source ids, in
 * every model that stores one - not just the manga row.
 */
class EXHMigrationsTest {

    private val delegatedHitomi = Hitomi.HITOMI_SOURCE_IDS.first()

    @Test
    fun `a manga from the pre-delegation hitomi source moves to the delegated source`() {
        val manga = Manga.create().copy(source = HITOMI_OLD_ID)

        EXHMigrations.migrateBackupEntry(manga).source shouldBe delegatedHitomi
    }

    @Test
    fun `a merge reference, saved search, feed and source filter follow the same move`() {
        EXHMigrations.migrateBackupMergedEntry(
            BackupMergedEntry(mangaSourceId = HITOMI_OLD_ID),
        ).mangaSourceId shouldBe delegatedHitomi

        EXHMigrations.migrateBackupSavedSearch(
            BackupSavedSearch(source = HITOMI_OLD_ID),
        ).source shouldBe delegatedHitomi

        EXHMigrations.migrateBackupFeed(
            BackupFeed(source = HITOMI_OLD_ID),
        ).source shouldBe delegatedHitomi

        EXHMigrations.migrateSourceIds(setOf(HITOMI_OLD_ID.toString())) shouldBe
            setOf(delegatedHitomi.toString())
    }

    @Test
    fun `a legacy hitomi url is canonicalised on restore`() {
        val fromOld = Manga.create().copy(
            source = HITOMI_OLD_ID,
            url = "/manga/some-slug-123.html",
        )
        EXHMigrations.migrateBackupEntry(fromOld).url shouldBe
            "https://hitomi.la/galleries/123.html"

        val fromDelegated = Manga.create().copy(
            source = delegatedHitomi,
            url = "https://www.hitomi.la/galleries/456.html?x=1",
        )
        EXHMigrations.migrateBackupEntry(fromDelegated).url shouldBe
            "https://hitomi.la/galleries/456.html"
    }

    @Test
    fun `every hitomi type path is canonicalised and unparseable urls are unchanged on restore`() {
        listOf(
            "/doujinshi/some-slug-123.html" to "https://hitomi.la/galleries/123.html",
            "/imageset/some-slug-123.html" to "https://hitomi.la/galleries/123.html",
            "/cg/some-slug-123.html" to "https://hitomi.la/galleries/123.html",
            "/artistcg/some-slug-123.html" to "https://hitomi.la/galleries/123.html",
            "/gamecg/some-slug-123.html" to "https://hitomi.la/galleries/123.html",
            "/cosplay/some-slug-123.html" to "https://hitomi.la/galleries/123.html",
            "https://www.hitomi.la/reader/some-slug-123.html?x=1#f" to
                "https://hitomi.la/galleries/123.html",
            "/manga/not-a-number.html" to "/manga/not-a-number.html",
            "/foo/123.html" to "/foo/123.html",
        ).forEach { (url, expected) ->
            EXHMigrations.migrateBackupEntry(
                Manga.create().copy(source = delegatedHitomi, url = url),
            ).url shouldBe expected
            EXHMigrations.migrateHitomiSourceAndUrl(delegatedHitomi, url) shouldBe
                (delegatedHitomi to expected)
        }

        val fromOldUnparseable = EXHMigrations.migrateBackupEntry(
            Manga.create().copy(source = HITOMI_OLD_ID, url = "/foo/123.html"),
        )
        fromOldUnparseable.source shouldBe delegatedHitomi
        fromOldUnparseable.url shouldBe "/foo/123.html"

        val nonHitomi = Manga.create().copy(source = 123L, url = "/doujinshi/some-slug-123.html")
        EXHMigrations.migrateBackupEntry(nonHitomi) shouldBe nonHitomi
    }

    @Test
    fun `migrate hitomi source and url maps the old id to the first delegated id`() {
        EXHMigrations.migrateHitomiSourceAndUrl(
            HITOMI_OLD_ID,
            "/doujinshi/some-slug-123.html",
        ) shouldBe (delegatedHitomi to "https://hitomi.la/galleries/123.html")
        EXHMigrations.migrateHitomiSourceAndUrl(
            HITOMI_OLD_ID,
            "/foo/123.html",
        ) shouldBe (delegatedHitomi to "/foo/123.html")
        EXHMigrations.migrateHitomiSourceAndUrl(
            delegatedHitomi,
            "/imageset/some-slug-456.html",
        ) shouldBe (delegatedHitomi to "https://hitomi.la/galleries/456.html")
        EXHMigrations.migrateHitomiSourceAndUrl(
            123L,
            "/doujinshi/some-slug-789.html",
        ) shouldBe (123L to "/doujinshi/some-slug-789.html")
    }

    @Test
    fun `unrelated source ids are left alone`() {
        EXHMigrations.migrateBackupEntry(Manga.create().copy(source = 123L)).source shouldBe 123L
        EXHMigrations.migrateSourceIds(setOf("123")) shouldBe setOf("123")
    }

    @Test
    fun `merge references canonicalise hitomi urls for old and delegated source ids`() {
        val fromOld = EXHMigrations.migrateBackupMergedEntry(
            BackupMergedEntry(
                mangaSourceId = HITOMI_OLD_ID,
                mangaUrl = "/manga/some-slug-123.html",
            ),
        )
        fromOld.mangaSourceId shouldBe delegatedHitomi
        fromOld.mangaUrl shouldBe "https://hitomi.la/galleries/123.html"

        val fromDelegated = EXHMigrations.migrateBackupMergedEntry(
            BackupMergedEntry(
                mangaSourceId = delegatedHitomi,
                mangaUrl = "https://www.hitomi.la/manga/456.html?x=1#frag",
            ),
        )
        fromDelegated.mangaSourceId shouldBe delegatedHitomi
        fromDelegated.mangaUrl shouldBe "https://hitomi.la/galleries/456.html"

        val canonical = EXHMigrations.migrateBackupMergedEntry(
            BackupMergedEntry(
                mangaSourceId = delegatedHitomi,
                mangaUrl = "https://hitomi.la/galleries/789.html",
            ),
        )
        canonical.mangaUrl shouldBe "https://hitomi.la/galleries/789.html"
    }

    @Test
    fun `non hitomi merge references keep their source and url`() {
        val ref = BackupMergedEntry(
            mangaSourceId = 123L,
            mangaUrl = "/manga/some-slug-123.html",
        )

        EXHMigrations.migrateBackupMergedEntry(ref) shouldBe ref
    }
}
// KUN <--
