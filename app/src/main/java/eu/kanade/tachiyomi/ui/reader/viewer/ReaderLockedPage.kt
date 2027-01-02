package eu.kanade.tachiyomi.ui.reader.viewer

import android.annotation.SuppressLint
import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AbstractComposeView
import eu.kanade.presentation.reader.ReaderLockedChapter
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.model.LockedPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun ReaderLockedPage(
    page: LockedPage,
    activity: ReaderActivity,
    onButtonPressChange: ((pressed: Boolean) -> Unit)? = null,
) {
    val status by page.statusFlow.collectAsState()
    // KNS --> The chapter of a merged entry has its own source, which is looked up in the database
    val url by produceState<String?>(null, page) {
        value = withContext(Dispatchers.IO) { activity.viewModel.getChapterUrl(page.chapter) }
    }
    // KNS <--
    ReaderLockedChapter(
        chapter = page.chapter.chapter,
        status = status,
        onLoad = { activity.viewModel.loadLockedChapter(page) },
        onOpenInWebView = url?.let { chapterUrl -> { activity.openInWebView(chapterUrl) } },
        modifier = Modifier.fillMaxSize(),
        onButtonPressChange = onButtonPressChange,
    )
}

@SuppressLint("ViewConstructor")
open class ReaderLockedPageView(
    context: Context,
    private val activity: ReaderActivity,
    private val onButtonPressChange: ((pressed: Boolean) -> Unit)? = null,
) : AbstractComposeView(context) {

    private var page by mutableStateOf<LockedPage?>(null)

    fun bind(page: LockedPage) {
        this.page = page
    }

    @Composable
    override fun Content() {
        val page = page ?: return
        ReaderThemedContent(context) {
            ReaderLockedPage(page, activity, onButtonPressChange)
        }
    }
}
