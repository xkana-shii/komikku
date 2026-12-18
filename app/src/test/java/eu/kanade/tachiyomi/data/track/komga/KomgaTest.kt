package eu.kanade.tachiyomi.data.track.komga

import android.content.Context
import eu.kanade.tachiyomi.source.online.HttpSource
import io.kotest.matchers.nulls.shouldBeNull
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import mihon.app.di.AppGraph
import mihon.core.metro.GraphProvider
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar

class KomgaTest {

    private val sourceManager = mockk<SourceManager>()

    private lateinit var previousInjekt: InjektScope

    @BeforeEach
    fun setUp() {
        previousInjekt = Injekt
        // The fork's BaseTracker resolves its preferences and the Komga source from the Metro graph
        // (`Injekt.get<Context>().appGraph`), so the scope has to provide an app graph.
        val appGraph = mockk<AppGraph>(relaxed = true)
        every { appGraph.sourceManager } returns sourceManager
        val context = mockk<Context>(moreInterfaces = arrayOf(GraphProvider::class))
        every { context.applicationContext } returns context
        every { (context as GraphProvider<AppGraph>).graph } returns appGraph
        Injekt = InjektScope(DefaultRegistrar()).apply {
            addSingleton(context)
        }
    }

    @AfterEach
    fun tearDown() {
        Injekt = previousInjekt
    }

    @Test
    fun `a title whose extension throws an Error building its client gets no match`() = runBlocking {
        // Like an extension calling TODO()
        val source = mockk<HttpSource> { every { client } throws NotImplementedError("client") }
        coEvery { sourceManager.get(SOURCE_ID) } returns source
        val manga = Manga.create().copy(id = 1L, source = SOURCE_ID, url = "/api/v1/series/1")

        Komga(TRACKER_ID).match(manga).shouldBeNull()
    }

    private companion object {
        const val SOURCE_ID = 1L
        const val TRACKER_ID = 6L
    }
}
