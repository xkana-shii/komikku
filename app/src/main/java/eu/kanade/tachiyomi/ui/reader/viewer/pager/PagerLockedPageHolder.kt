package eu.kanade.tachiyomi.ui.reader.viewer.pager

import android.annotation.SuppressLint
import android.content.Context
import eu.kanade.tachiyomi.ui.reader.model.LockedPage
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderLockedPageView
import eu.kanade.tachiyomi.widget.ViewPagerAdapter

@SuppressLint("ViewConstructor")
class PagerLockedPageHolder(
    readerThemedContext: Context,
    viewer: PagerViewer,
    page: LockedPage,
) : ReaderLockedPageView(
    context = readerThemedContext,
    activity = viewer.activity,
    onButtonPressChange = { pressed -> viewer.pager.setGestureDetectorEnabled(!pressed) },
),
    ViewPagerAdapter.PositionableView {

    // KNS --> The adapter's items are pairs of pages
    override val item: Any = page to null
    // KNS <--

    init {
        bind(page)
    }
}
