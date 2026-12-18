package eu.kanade.tachiyomi.data.sync

import eu.kanade.tachiyomi.data.backup.models.BackupManga
import komikun.hitomi.HitomiIdentity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.Manga

/**
 * Hitomi URL normalization used by the sync favorite/non-favorite lookup: a legacy remote URL or
 * the old in-app source id must match the canonical local row, while two Hitomi language sources
 * and every non-Hitomi source stay distinct.
 */
class SyncManagerHitomiTest {

    private fun local(source: Long, url: String) = Manga.create().copy(source = source, url = url)

    private fun remote(source: Long, url: String) = BackupManga(source = source, url = url, title = "M")

    @Test
    fun `a canonical local favorite matches a legacy remote url and the remote converges`() {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val index = localMangaIndexByNormalizedKey(listOf(local(delegated, canonical)))
        val remote = remote(delegated, "/doujinshi/slug-123.html")

        val key = normalizedRemoteMangaKey(remote)

        assertEquals(local(delegated, canonical), index[key])
        assertEquals(delegated, remote.source)
        assertEquals(canonical, remote.url)
    }

    @Test
    fun `a legacy local row matches a canonical remote url`() {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val index = localMangaIndexByNormalizedKey(
            listOf(local(delegated, "/manga/legacy-slug-123.html")),
        )
        val remote = remote(delegated, canonical)

        val key = normalizedRemoteMangaKey(remote)

        assertNotNull(index[key])
        assertEquals("/manga/legacy-slug-123.html", index.getValue(key).url)
        assertEquals(canonical, remote.url)
    }

    @Test
    fun `nonfavorite lookup uses the same normalized identity and converges`() {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val index = localMangaIndexByNormalizedKey(
            listOf(local(delegated, "/imageset/legacy-slug-123.html")),
        )
        val remote = remote(delegated, canonical)

        val key = normalizedRemoteMangaKey(remote)

        assertNotNull(index[key])
        assertEquals(canonical, remote.url)
    }

    @Test
    fun `the old hitomi source id maps to the first delegated source when matching`() {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val index = localMangaIndexByNormalizedKey(listOf(local(delegated, canonical)))
        val remote = remote(HitomiIdentity.OLD_SOURCE_ID, "/doujinshi/slug-123.html")

        val key = normalizedRemoteMangaKey(remote)

        assertNotNull(index[key])
        assertEquals(delegated, remote.source)
        assertEquals(canonical, remote.url)
    }

    @Test
    fun `two hitomi language sources never match each other`() {
        val all = HitomiIdentity.SOURCE_IDS.first()
        val english = HitomiIdentity.SOURCE_IDS[1]
        val canonical = "https://hitomi.la/galleries/123.html"
        val index = localMangaIndexByNormalizedKey(listOf(local(all, canonical)))
        val remote = remote(english, "/doujinshi/slug-123.html")

        val key = normalizedRemoteMangaKey(remote)

        assertNull(index[key])
        // The remote still converges its own URL while keeping its language source.
        assertEquals(english, remote.source)
        assertEquals(canonical, remote.url)
    }

    @Test
    fun `non-hitomi identities stay exact`() {
        val index = localMangaIndexByNormalizedKey(listOf(local(42L, "/doujinshi/slug-123.html")))
        val remote = remote(42L, "/doujinshi/slug-123.html")

        val key = normalizedRemoteMangaKey(remote)

        assertNotNull(index[key])
        assertEquals(42L, remote.source)
        assertEquals("/doujinshi/slug-123.html", remote.url)

        val canonicalLooking = remote(42L, "https://hitomi.la/galleries/123.html")
        val canonicalKey = normalizedRemoteMangaKey(canonicalLooking)
        assertNull(index[canonicalKey])
        assertEquals("https://hitomi.la/galleries/123.html", canonicalLooking.url)
    }
}
