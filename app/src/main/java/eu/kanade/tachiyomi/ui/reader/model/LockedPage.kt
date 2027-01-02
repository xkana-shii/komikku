package eu.kanade.tachiyomi.ui.reader.model

import kotlin.math.min

class LockedPage(override var chapter: ReaderChapter) : ReaderPage(0) {

    // KNS --> Never next to another page in the double page layout
    init {
        fullPage = true
    }
    // KNS <--

    val current: ReaderPage
        get() = chapter.pages?.let { it[min(chapter.requestedPage, it.lastIndex)] } ?: this
}
