package eu.kanade.tachiyomi.ui.reader.model

import eu.kanade.tachiyomi.source.model.Page
import java.io.InputStream

open class ReaderPage(
    @Suppress("OVERRIDE_DEPRECATION")
    override val index: Int,
    url: String = "",
    imageUrl: String? = null,
    musicKey: String? = null,
    // SY -->
    /** Value to check if this page is used to as if it was too wide */
    var shiftedPage: Boolean = false,
    /** Value to check if a page is can be doubled up, but can't because the next page is too wide */
    var isolatedPage: Boolean = false,
    // SY <--
    var stream: (() -> InputStream)? = null,
) : Page(index, url, imageUrl, musicKey), ReaderItem {

    // KUN -->
    @Suppress("OVERRIDE_DEPRECATION")
    override val number: Int
        get() = index + 1
    // KUN <--

    open lateinit var chapter: ReaderChapter

    /** Opens the music of a page read from an archive, which the player can't reach by [musicKey]. */
    var musicStream: (() -> InputStream)? = null

    /** Value to check if a page is too wide to be doubled up */
    var fullPage: Boolean = false
        set(value) {
            field = value
            if (value) shiftedPage = false
        }

    /** Set by a viewer before the download; filled during [Page.State.DownloadImage]. */
    @Volatile
    var downloadStream: DownloadStream? = null
}
