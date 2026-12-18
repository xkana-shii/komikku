package komikun.titlefilter

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import mihon.feature.migration.list.search.SmartSourceSearchEngine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SmartSourceSearchEngineTitleFilterTest {

    private fun recordingSource(id: Long, queries: MutableList<String>): Source = mockk {
        every { this@mockk.id } returns id
        every { getFilterList() } returns FilterList()
        coEvery { getSearchManga(any(), any(), any()) } answers {
            queries += secondArg<String>()
            MangasPage(emptyList(), false)
        }
    }

    @Test
    fun `regularSearch applies the title filter to the source query`() = runBlocking {
        val queries = mutableListOf<String>()
        val source = recordingSource(42L, queries)
        val calls = mutableListOf<Pair<Long, String>>()
        val engine = SmartSourceSearchEngine(
            extraSearchParams = null,
            titleFilter = { sourceId, title ->
                calls += sourceId to title
                "Filtered Title"
            },
        )

        assertNull(engine.regularSearch(source, "Raw [Official] Title"))

        assertEquals(listOf(42L to "Raw [Official] Title"), calls)
        assertEquals(listOf("Filtered Title"), queries)
    }

    @Test
    fun `deepSearch filters the raw title before deep normalization`() = runBlocking {
        val queries = mutableListOf<String>()
        val source = recordingSource(7L, queries)
        val calls = mutableListOf<Pair<Long, String>>()
        val engine = SmartSourceSearchEngine(
            extraSearchParams = null,
            titleFilter = { sourceId, title ->
                calls += sourceId to title
                "Clean Title"
            },
        )

        assertNull(engine.deepSearch(source, "Raw [Noise] Title"))

        assertEquals(listOf(7L to "Raw [Noise] Title"), calls)
        assertTrue(queries.isNotEmpty())
        assertTrue(queries.all { it.contains("clean") || it.contains("title") })
        assertFalse(queries.any { it.contains("raw") || it.contains("noise") })
    }
}
