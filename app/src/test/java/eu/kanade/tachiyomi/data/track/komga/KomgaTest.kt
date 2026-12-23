package eu.kanade.tachiyomi.data.track.komga

import eu.kanade.tachiyomi.data.track.TrackerDependencies
import eu.kanade.tachiyomi.source.online.HttpSource
import io.kotest.matchers.nulls.shouldBeNull
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager

class KomgaTest {

    private val sourceManager = mockk<SourceManager>()

    private val dependencies = TrackerDependencies(
        context = mockk(),
        trackPreferences = mockk(relaxed = true),
        networkHelper = lazy { mockk() },
        addTracks = lazy { mockk() },
        upsertTrack = lazy { mockk() },
    )

    @Test
    fun `a title whose extension throws an Error building its client gets no match`() = runBlocking {
        // Like an extension calling TODO()
        val source = mockk<HttpSource> { every { client } throws NotImplementedError("client") }
        coEvery { sourceManager.get(SOURCE_ID) } returns source
        val manga = Manga.create().copy(id = 1L, source = SOURCE_ID, url = "/api/v1/series/1")

        Komga(
            dependencies = dependencies,
            json = Json,
            getManga = lazy { mockk() },
            getMergedMangaById = lazy { mockk() },
            sourceManager = lazyOf(sourceManager),
        ).match(manga).shouldBeNull()
    }

    private companion object {
        const val SOURCE_ID = 1L
    }
}
