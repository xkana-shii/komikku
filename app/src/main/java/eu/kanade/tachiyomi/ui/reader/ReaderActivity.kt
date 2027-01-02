package eu.kanade.tachiyomi.ui.reader

import android.Manifest
import android.app.assist.AssistContent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asAndroidColorFilter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.getSystemService
import androidx.core.net.toUri
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.Inject
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.connections.service.ConnectionsPreferences
import eu.kanade.domain.manga.model.readingMode
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.presentation.reader.ChapterListDialog
import eu.kanade.presentation.reader.DisplayRefreshHost
import eu.kanade.presentation.reader.OrientationSelectDialog
import eu.kanade.presentation.reader.ReaderContentOverlay
import eu.kanade.presentation.reader.ReaderNavigationOverlay
import eu.kanade.presentation.reader.ReaderNavigationOverlayState
import eu.kanade.presentation.reader.ReaderPageActionsDialog
import eu.kanade.presentation.reader.ReaderPageIndicator
import eu.kanade.presentation.reader.ReadingModeSelectDialog
import eu.kanade.presentation.reader.appbars.ReaderAppBars
import eu.kanade.presentation.reader.components.ChapterNavigatorType
import eu.kanade.presentation.reader.settings.ReaderSettingsDialog
import eu.kanade.presentation.theme.TachiyomiTheme
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.connections.discord.DiscordRPCService
import eu.kanade.tachiyomi.data.connections.discord.ReaderData
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.base.activity.BaseActivity
import eu.kanade.tachiyomi.ui.base.place.PlaceStore
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel.SetAsCoverResult.AddToLibraryFirst
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel.SetAsCoverResult.Error
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel.SetAsCoverResult.Success
import eu.kanade.tachiyomi.ui.reader.loader.HttpPageLoader
import eu.kanade.tachiyomi.ui.reader.model.LockedPage
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.setting.ReaderOrientation
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReaderSettingsViewModel
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import eu.kanade.tachiyomi.ui.reader.viewer.LocalPageColorFilter
import eu.kanade.tachiyomi.ui.reader.viewer.Viewer
import eu.kanade.tachiyomi.ui.reader.viewer.pager.PagerViewer
import eu.kanade.tachiyomi.ui.reader.viewer.pager.R2LPagerViewer
import eu.kanade.tachiyomi.ui.reader.viewer.webgpu.WebGpuViewer
import eu.kanade.tachiyomi.ui.reader.viewer.webtoon.WebtoonViewer
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import eu.kanade.tachiyomi.util.system.openInBrowser
import eu.kanade.tachiyomi.util.system.readerBackgroundColor
import eu.kanade.tachiyomi.util.system.toShareIntent
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.view.setComposeContent
import exh.source.isEhBasedSource
import exh.util.defaultReaderType
import exh.util.mangaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import logcat.LogPriority
import mihon.app.di.AppGraph
import mihon.core.metro.metroGraph
import tachiyomi.core.common.Constants
import tachiyomi.core.common.i18n.pluralStringResource
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.system.UrlUtils
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.BookmarkColor
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.domain.manga.model.asMangaCover
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.presentation.core.util.collectAsState
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import kotlin.time.Duration.Companion.seconds
import androidx.compose.ui.graphics.Color as ComposeColor

class ReaderActivity : BaseActivity() {

    private val graph: AppGraph by lazy { metroGraph() }

    companion object {
        fun newIntent(
            context: Context,
            mangaId: Long?,
            chapterId: Long?,
            // SY -->
            page: Int? = null,
            // SY <--
            loadLocked: Boolean = false,
        ): Intent {
            return Intent(context, ReaderActivity::class.java).apply {
                putExtra("manga", mangaId)
                putExtra("chapter", chapterId)
                // SY -->
                putExtra("page", page)
                // SY <--
                putExtra("load_locked", loadLocked)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        }
    }

    @Inject private lateinit var readerPreferences: ReaderPreferences

    @Inject private lateinit var preferences: BasePreferences

    // KMK -->
    @Inject private lateinit var uiPreferences: UiPreferences
    val themeCoverBased get() = uiPreferences.themeCoverBased.get()
    // KMK <--

    // AM (CONNECTIONS) -->
    @Inject private lateinit var connectionsPreferences: ConnectionsPreferences
    // <-- AM (CONNECTIONS)

    val viewModel by viewModels<ReaderViewModel> { graph.viewModelFactory }
    val settingsViewModel by viewModels<ReaderSettingsViewModel> {
        viewModelFactory {
            initializer {
                ReaderSettingsViewModel(
                    readerState = viewModel.state,
                    // KUN -->
                    // The fork's settings view model takes the reader state and the manga's setters
                    // rather than the ReaderViewModel itself. `readingMode` is resolved through the same
                    // `getMangaReadingMode` this activity builds the viewer from, so the settings page
                    // and the viewer agree, auto-webtoon resolution (R45) included.
                    onChangeReadingMode = viewModel::setMangaReadingMode,
                    onChangeOrientation = viewModel::setMangaOrientationType,
                    // KUN <--
                    preferences = readerPreferences,
                    basePreferences = preferences,
                    // KUN -->
                    resolveReadingMode = { ReadingMode.fromPreference(viewModel.getMangaReadingMode()) },
                    // KUN <--
                )
            }
        }
    }
    private var assistUrl: String? = null

    private var menuToggleToast: Toast? = null

    /** Whether the reader is scrolling or turning pages on its own, until a touch, a key or the menu stops it. */
    private var isAutoScrolling by mutableStateOf(false)

    // SY -->
    private var isAutoScrollPaused by mutableStateOf(false)

    /** Seconds per screen that speed gestures set for the current auto scroll, over the saved interval. */
    private var autoScrollIntervalOverride: Float? by mutableStateOf(null)

    private var autoScrollToast: Toast? = null
    // SY <--
    private var readingModeToast: Toast? = null
    private val displayRefreshHost by lazy { DisplayRefreshHost(readerPreferences) }

    private val musicPlayer by lazy { ReaderMusicPlayer(this, lifecycleScope) }

    // KNS -->
    private var musicPageJob: Job? = null
    // KNS <--

    // KUN -->
    private val navigationOverlayState = ReaderNavigationOverlayState()
    // KUN <--

    private val windowInsetsController by lazy { WindowInsetsControllerCompat(window, window.decorView) }

    // KUN -->
    // Whether the viewer is still being loaded. The Compose root draws the loading chrome over it
    // (upstream 00335b2a70) instead of the activity adding a progress view to its container.
    private var isLoadingViewer by mutableStateOf(false)
    // KUN <--

    /**
     * Viewer used to display the pages (pager, webtoon, ...).
     */
    private val viewerFlow = MutableStateFlow<Viewer?>(null)
    private val viewer: Viewer? inline get() = viewerFlow.value

    var isScrollingThroughPages = false
        private set

    /**
     * Called when the activity is created. Initializes the presenter and configuration.
     */
    override fun onCreate(savedInstanceState: Bundle?) {
        graph.inject(this)
        registerSecureActivity(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(
                OVERRIDE_TRANSITION_OPEN,
                R.anim.shared_axis_x_push_enter,
                R.anim.shared_axis_x_push_exit,
            )
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(R.anim.shared_axis_x_push_enter, R.anim.shared_axis_x_push_exit)
        }

        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        windowInsetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        super.onCreate(savedInstanceState)

        // KUN -->
        // Upstream 00335b2a70 draws the reader through Compose: one Compose root holds the viewer,
        // the chrome and the dialogs, replacing the XML binding the activity used to inflate.
        setComposeContent {
            ReaderScreen()
            // KNS -->
            eu.kanade.presentation.components.CloudflareChallengeDialog(this@ReaderActivity)
            // KNS <--
        }
        // KUN <--

        if (!viewModel.hasValidArgs) {
            finish()
            return
        }

        NotificationReceiver.dismissNotification(
            this,
            viewModel.mangaId.hashCode(),
            Notifications.ID_NEW_CHAPTERS,
        )

        settingsViewModel.brightness
            .onEach(::setCustomBrightnessValue)
            .launchIn(lifecycleScope)
        // KUN -->
        // The tap zones are drawn by the Compose overlay: the viewer publishes its navigator into
        // `settingsViewModel.navigation` (upstream 00335b2a70) and this pushes it into the overlay.
        // The fork reads the "new user" flag here rather than through the settings view model, so the
        // overlay is still shown once to a reader new to the app.
        val showOverlayForNewUser = readerPreferences.showNavigationOverlayNewUser.get().also { first ->
            if (first) readerPreferences.showNavigationOverlayNewUser.set(false)
        }
        settingsViewModel.navigation
            .filterNotNull()
            .onEach { navigation ->
                val showOnStart = showOverlayForNewUser ||
                    settingsViewModel.general.value.navigationOverlayOnStart
                navigationOverlayState.setNavigation(navigation, showOnStart)
            }
            .launchIn(lifecycleScope)
        // The display profile is a loaded image the SSIV decoders read (KMK), not a value in the
        // settings plane, so it keeps its own observer.
        preferences.displayProfile.changes()
            .onEach { setDisplayProfile(it) }
            .launchIn(lifecycleScope)
        // The dual page engine's own reactions to the SY layout preferences. Step 4 rebuilds it.
        readerPreferences.pageLayout.changes()
            .drop(1)
            .onEach {
                viewModel.setDoublePages(
                    // KUN --> the viewer is owned by the activity (upstream ca028cb657)
                    (viewer as? PagerViewer)
                        ?.doublePages
                        ?: false,
                    // KUN <--
                )
            }
            .launchIn(lifecycleScope)

        readerPreferences.dualPageSplitPaged.changes()
            .drop(1)
            .onEach {
                // KUN --> the viewer is owned by the activity (upstream ca028cb657)
                if (viewer !is PagerViewer) return@onEach
                // KUN <--
                reloadChapters(
                    !it &&
                        when (ReaderPreferences.PageLayout.fromValue(readerPreferences.pageLayout.get())) {
                            ReaderPreferences.PageLayout.DOUBLE_PAGES -> true
                            ReaderPreferences.PageLayout.AUTOMATIC ->
                                resources.configuration.orientation ==
                                    Configuration.ORIENTATION_LANDSCAPE
                            else -> false
                        },
                    true,
                )
            }
            .launchIn(lifecycleScope)
        // KUN <--
        setMenuVisibility(viewModel.state.value.menuVisible)

        // SY -->
        combine(
            viewerFlow,
            snapshotFlow { isAutoScrolling },
            viewModel.state.map { it.menuVisible }.distinctUntilChanged(),
            readerPreferences.autoscrollGesturesEnabled.changes(),
            readerPreferences.autoScroll.changes(),
        ) { viewer, isAutoScrolling, menuVisible, gesturesEnabled, autoScrollControls ->
            val gesturesAvailable = gesturesEnabled && !menuVisible
            (viewer as? WebtoonViewer)?.setAutoScrollGestures(
                active = gesturesAvailable && isAutoScrolling,
                startable = gesturesAvailable && !isAutoScrolling && autoScrollControls,
            )
        }
            .launchIn(lifecycleScope)
        // SY <--

        readerPreferences.playMusic.changes()
            .onEach { musicPlayer.enabled = it }
            .launchIn(lifecycleScope)

        // Finish when incognito mode is disabled
        preferences.incognitoMode.changes()
            .drop(1)
            .onEach { if (!it) finish() }
            .launchIn(lifecycleScope)

        viewModel.state
            .map { it.initError }
            .distinctUntilChanged()
            .filterNotNull()
            .onEach(::setInitialChapterError)
            .launchIn(lifecycleScope)

        viewModel.state
            .map { it.isLoadingAdjacentChapter }
            .distinctUntilChanged()
            .onEach(::setProgressDialog)
            .launchIn(lifecycleScope)

        viewModel.state
            .map { it.manga }
            .distinctUntilChanged()
            .filterNotNull()
            .onEach { updateViewer() }
            .launchIn(lifecycleScope)

        viewModel.state
            .map { it.viewerChapters }
            .distinctUntilChanged()
            .filterNotNull()
            .onEach(::setChapters)
            .launchIn(lifecycleScope)

        viewModel.eventFlow
            .onEach { event ->
                when (event) {
                    ReaderViewModel.Event.ReloadViewerChapters -> {
                        viewModel.state.value.viewerChapters?.let(::setChapters)
                    }
                    ReaderViewModel.Event.PageChanged -> {
                        displayRefreshHost.flash()
                    }
                    is ReaderViewModel.Event.SetOrientation -> {
                        setOrientation(event.orientation)
                    }
                    is ReaderViewModel.Event.SavedImage -> {
                        onSaveImageResult(event.result)
                    }
                    is ReaderViewModel.Event.ShareImage -> {
                        onShareImageResult(event.uri, event.page /* SY --> */, event.secondPage /* SY <-- */)
                    }
                    is ReaderViewModel.Event.CopyImage -> {
                        onCopyImageResult(event.uri)
                    }
                    is ReaderViewModel.Event.SetCoverResult -> {
                        onSetAsCoverResult(event.result)
                    }
                }
            }
            .launchIn(lifecycleScope)
    }

    // KUN -->
    // KMK: the reader's chrome is drawn in the cover-seeded theme (R19). `setComposeOverlay` wrapped
    // the old `ComposeView` in it; the Compose root does the same, so the seed survives the move.
    @Composable
    private fun ReaderScreen() {
        // KMK -->
        TachiyomiTheme(
            seedColor = seedColorState().takeIf { themeCoverBased },
            typography = MaterialTheme.typography.copy(
                bodyLarge = MaterialTheme.typography.bodySmall,
            ),
        ) {
            val context = LocalContext.current
            // KMK <--
            val state by viewModel.state.collectAsState()
            val general by settingsViewModel.general.collectAsState()
            val showPageNumber by readerPreferences.showPageNumber.collectAsState()
            val flashOnPageChange by readerPreferences.flashOnPageChange.collectAsState()
            val colorOverlayEnabled by readerPreferences.colorFilter.collectAsState()
            val colorOverlay by readerPreferences.colorFilterValue.collectAsState()
            val colorOverlayMode by readerPreferences.colorFilterMode.collectAsState()

            val backgroundColor = remember(general.theme) {
                ComposeColor(baseContext.readerBackgroundColor(general.theme))
            }
            val colorOverlayBlendMode = remember(colorOverlayMode) {
                ReaderPreferences.ColorFilterMode.getOrNull(colorOverlayMode)?.second
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(backgroundColor)
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            navigationOverlayState.hide()
                            if (!isAutoScrolling) return@awaitEachGesture
                            // SY -->
                            // The long strip's gestures pause or stop it instead
                            if (viewer is WebtoonViewer && readerPreferences.autoscrollGesturesEnabled.get()) {
                                return@awaitEachGesture
                            }
                            // SY <--
                            isAutoScrolling = false
                            // A touch that stops auto scrolling does only that, not also turn a page or open the menu
                            down.consume()
                            do {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                event.changes.forEach { it.consume() }
                            } while (event.changes.any { it.pressed })
                        }
                    }
                    .then(if (general.keepScreenOn || isAutoScrolling) Modifier.keepScreenOn() else Modifier),
            ) {
                ReaderViewer()

                if (isAutoScrolling) {
                    AutoScroll()
                }

                if (isLoadingViewer) {
                    // KUN --> R20: the seed reaches this spinner from ReaderScreen's ambient theme
                    LoadingScreen()
                    // KUN <--
                    return@Box
                }

                ReaderContentOverlay(
                    brightness = state.brightnessOverlayValue,
                    color = colorOverlay.takeIf { colorOverlayEnabled },
                    colorBlendMode = colorOverlayBlendMode,
                )

                if (!state.menuVisible && showPageNumber) {
                    ReaderPageIndicator(
                        // SY -->
                        currentPage = state.currentPageText,
                        // SY <--
                        totalPages = state.totalPages,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding(),
                    )
                }

                if (flashOnPageChange) {
                    DisplayRefreshHost(hostState = displayRefreshHost)
                }

                ReaderNavigationOverlay(state = navigationOverlayState)

                AppBars(state = state)
            }

            // KMK -->
            val externalStoragePermissionNotGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
                context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_DENIED
            val permissionRequester = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission(),
                onResult = {
                    toast(KMR.strings.permission_writing_external_storage_succeed)
                },
            )
            // KMK <--

            val onDismissRequest = viewModel::closeDialog
            when (state.dialog) {
                is ReaderViewModel.Dialog.Loading -> {
                    AlertDialog(
                        onDismissRequest = {},
                        confirmButton = {},
                        text = {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CircularProgressIndicator(
                                    // KMK -->
                                    color = MaterialTheme.colorScheme.primary,
                                    // KMK <--
                                )
                                Text(stringResource(MR.strings.loading))
                            }
                        },
                    )
                }

                is ReaderViewModel.Dialog.Settings -> {
                    ReaderSettingsDialog(
                        onDismissRequest = onDismissRequest,
                        onShowMenus = { setMenuVisibility(true) },
                        onHideMenus = { setMenuVisibility(false) },
                        viewModel = settingsViewModel,
                    )
                }

                is ReaderViewModel.Dialog.ReadingModeSelect -> {
                    ReadingModeSelectDialog(
                        onDismissRequest = onDismissRequest,
                        viewModel = settingsViewModel,
                        onChange = { stringRes ->
                            menuToggleToast?.cancel()
                            if (!readerPreferences.showReadingMode.get()) {
                                menuToggleToast = toast(stringRes)
                            }
                        },
                    )
                }

                is ReaderViewModel.Dialog.OrientationModeSelect -> {
                    OrientationSelectDialog(
                        onDismissRequest = onDismissRequest,
                        viewModel = settingsViewModel,
                        onChange = { stringRes ->
                            menuToggleToast?.cancel()
                            menuToggleToast = toast(stringRes)
                        },
                    )
                }

                is ReaderViewModel.Dialog.PageActions -> {
                    ReaderPageActionsDialog(
                        onDismissRequest = onDismissRequest,
                        onSetAsCover = viewModel::setAsCover,
                        onShare = viewModel::shareImage,
                        // SY -->
                        onSave = { extra ->
                            // KMK -->
                            if (externalStoragePermissionNotGranted) {
                                permissionRequester.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                            } else {
                                // KMK <--
                                viewModel.saveImage(extra)
                            }
                        },
                        // KUN --> the viewer is owned by the activity (upstream ca028cb657)
                        onShareCombined = { copyToClipboard ->
                            viewModel.shareImages(copyToClipboard, viewer as? PagerViewer)
                        },
                        // KUN <--
                        onSaveCombined = {
                            // KMK -->
                            if (externalStoragePermissionNotGranted) {
                                permissionRequester.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                            } else {
                                // KMK <--
                                // KUN -->
                                viewModel.saveImages(viewer as? PagerViewer)
                                // KUN <--
                            }
                        },
                        hasExtraPage = (state.dialog as? ReaderViewModel.Dialog.PageActions)?.extraPage != null,
                    )
                }

                is ReaderViewModel.Dialog.ChapterList -> {
                    var chapters by remember {
                        mutableStateOf(viewModel.getChapters().toList())
                    }
                    ChapterListDialog(
                        onDismissRequest = onDismissRequest,
                        viewModel = settingsViewModel,
                        chapters = chapters,
                        onClickChapter = {
                            viewModel.loadNewChapterFromDialog(it)
                            onDismissRequest()
                        },
                        onBookmark = { chapter ->
                            viewModel.toggleBookmark(chapter.id, !chapter.bookmark)
                            chapters = chapters.map {
                                if (it.chapter.id == chapter.id) {
                                    // KNS -->
                                    it.copy(
                                        chapter = chapter.copy(
                                            bookmark = !chapter.bookmark,
                                            bookmarkColor = BookmarkColor.DEFAULT_ID,
                                        ),
                                    )
                                    // KNS <--
                                } else {
                                    it
                                }
                            }.toList()
                        },
                        state.dateRelativeTime,
                        // KMK -->
                        onDownloadAction = { chapter, action ->
                            viewModel.handleDownloadAction(chapter, action)
                        },
                        // KMK <--
                    )
                }

                // KNS -->
                ReaderViewModel.Dialog.RereadPrompt -> AlertDialog(
                    onDismissRequest = onDismissRequest,
                    title = { Text(text = stringResource(KMR.strings.reread_prompt_title)) },
                    text = { Text(text = stringResource(KMR.strings.reread_prompt_message)) },
                    confirmButton = {
                        TextButton(onClick = viewModel::confirmStartReread) {
                            Text(text = stringResource(KMR.strings.reread_start))
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = onDismissRequest) {
                            Text(text = stringResource(MR.strings.action_cancel))
                        }
                    },
                )

                // KNS <--

                ReaderViewModel.Dialog.BoostPageHelp -> AlertDialog(
                    onDismissRequest = onDismissRequest,
                    confirmButton = {
                        TextButton(onClick = onDismissRequest) {
                            Text(text = stringResource(MR.strings.action_ok))
                        }
                    },
                    title = { Text(text = stringResource(SYMR.strings.eh_boost_page_help)) },
                    text = { Text(text = stringResource(SYMR.strings.eh_boost_page_help_message)) },
                )

                ReaderViewModel.Dialog.RetryAllHelp -> AlertDialog(
                    onDismissRequest = onDismissRequest,
                    confirmButton = {
                        TextButton(onClick = onDismissRequest) {
                            Text(text = stringResource(MR.strings.action_ok))
                        }
                    },
                    title = { Text(text = stringResource(SYMR.strings.eh_retry_all_help)) },
                    text = { Text(text = stringResource(SYMR.strings.eh_retry_all_help_message)) },
                )
                // SY <--
                null -> {}
            }
        }
    }
    // KUN <--

    /**
     * Called when the activity is destroyed. Cleans up the viewer and any view.
     */
    override fun onDestroy() {
        super.onDestroy()
        musicPlayer.release()
        viewer?.destroy()
        menuToggleToast?.cancel()
        readingModeToast?.cancel()
        // SY -->
        autoScrollToast?.cancel()
        // SY <--
    }

    override fun onPause() {
        viewModel.saveHistory()
        isAutoScrolling = false
        musicPlayer.pause()

        // AM (DISCORD) -->
        updateDiscordRPC(exitingReader = true)
        // <-- AM (DISCORD)

        // KNS -->
        eu.kanade.tachiyomi.network.interceptor.CloudflareChallengeCoordinator.onHostPaused(this)
        // KNS <--
        super.onPause()
    }

    // KNS -->
    override fun onStop() {
        super.onStop()
        val place = viewModel.currentPlace()
        when {
            isFinishing || place == null -> PlaceStore.clearReader(this)
            !isChangingConfigurations -> PlaceStore.saveReader(this, place)
        }
    }
    // KNS <--

    /**
     * Set menu visibility again on activity resume to apply immersive mode again if needed.
     * Helps with rotations.
     */
    override fun onResume() {
        super.onResume()
        // KNS -->
        eu.kanade.tachiyomi.network.interceptor.CloudflareChallengeCoordinator.onHostResumed(this)
        // KNS <--
        viewModel.restartReadTimer()
        musicPlayer.resume()

        // AM (DISCORD) -->
        updateDiscordRPC(exitingReader = false)
        // <-- AM (DISCORD)

        setMenuVisibility(viewModel.state.value.menuVisible)
    }

    /**
     * Called when the window focus changes. It sets the menu visibility to the last known state
     * to apply immersive mode again if needed.
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            setMenuVisibility(viewModel.state.value.menuVisible)
        }
    }

    override fun onProvideAssistContent(outContent: AssistContent) {
        super.onProvideAssistContent(outContent)
        assistUrl?.let { outContent.webUri = it.toUri() }
    }

    /**
     * Called when the user clicks the back key or the button on the toolbar. The call is
     * delegated to the presenter.
     */
    override fun finish() {
        viewModel.onActivityFinish()
        super.finish()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(
                OVERRIDE_TRANSITION_CLOSE,
                R.anim.shared_axis_x_pop_enter,
                R.anim.shared_axis_x_pop_exit,
            )
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(R.anim.shared_axis_x_pop_enter, R.anim.shared_axis_x_pop_exit)
        }
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_N) {
            loadNextChapter()
            return true
        } else if (keyCode == KeyEvent.KEYCODE_P) {
            loadPreviousChapter()
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    /**
     * Dispatches a key event. If the viewer doesn't handle it, call the default implementation.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Any key stops the auto scroll
        if (event.action == KeyEvent.ACTION_UP) isAutoScrolling = false
        val handled = viewer?.handleKeyEvent(event) ?: false
        return handled || super.dispatchKeyEvent(event)
    }

    /**
     * Dispatches a generic motion event. If the viewer doesn't handle it, call the default
     * implementation.
     */
    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        val handled = viewer?.handleGenericMotionEvent(event) ?: false
        return handled || super.dispatchGenericMotionEvent(event)
    }

    // KUN -->
    /**
     * Hosts the current viewer (upstream 00335b2a70). The reader's grayscale and inverted colours
     * reach the SSIV page images through [LocalPageColorFilter], and the WebGPU viewer - its pages
     * and its own transition, progress and error pages alike - through the layer
     * [WebGpuViewerHost] puts over its composition. The reader's own loading screen, bars and
     * overlays are outside both, and the SSIV transitions, spinners and error views keep theirs.
     */
    @Composable
    private fun ReaderViewer() {
        val viewer by viewerFlow.collectAsState()
        val general by settingsViewModel.general.collectAsState()
        val insets = when {
            !general.fullscreen -> WindowInsets.systemBars
            !general.drawUnderCutout -> WindowInsets.displayCutout
            else -> WindowInsets(0)
        }
        val colorFilter = remember(general.grayscale, general.invertedColors) {
            viewerColorFilter(general.grayscale, general.invertedColors)
        }

        CompositionLocalProvider(LocalPageColorFilter provides colorFilter) {
            key(viewer) {
                val modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(insets)
                // A WebGPU viewer's pages are the `webgpuviewer` surface, which reads no
                // [LocalPageColorFilter], so below API 34 the reader's colours are a hardware layer
                // over the viewer instead (`WebGpuViewerHost`), which takes that viewer's own
                // transition, progress and error pages with it. From API 34 on, the surface is a
                // `SurfaceView` in a layer of its own, which no ancestor can filter - the mechanism
                // this replaced could not filter it either.
                val currentViewer = viewer
                if (currentViewer is WebGpuViewer && Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    // The cover seed travels with the viewer: its own chrome is composed in the
                    // host's nested composition, which starts from an unseeded `TachiyomiTheme`.
                    WebGpuViewerHost(
                        viewer = currentViewer,
                        pageColorFilter = colorFilter,
                        modifier = modifier,
                        seedColor = seedColorState().takeIf { themeCoverBased },
                    )
                } else {
                    currentViewer?.Content(modifier)
                }
            }
        }
    }

    /**
     * Hosts [viewer] in a View of the reader's own, so the grayscale and inverted colours are a
     * hardware layer over it, as master's `viewerContainer.setLayerType` was.
     *
     * On API 26-33 the `webgpuviewer` surface is an `AndroidEmbeddedExternalSurface`, a TextureView
     * drawn into the hierarchy, so a layer paint on its host filters it.
     *
     * The layer is the WebGPU-only fallback, and what it covers is that viewer's whole composition:
     * its own chapter transition, progress and error pages are pages it draws, so they are filtered
     * along with the surface, exactly as master's container layer filtered them. The reader's own
     * loading screen, app bars and overlays are siblings of this view in the reader root, not inside
     * it, so they stay unfiltered. The SSIV viewers are not hosted here at all: their pages keep
     * [LocalPageColorFilter], so their transitions, spinners and error views keep their own colours.
     *
     * [seedColor] is the reader's cover seed (R19). The nested composition starts from
     * `setComposeContent`'s unseeded `TachiyomiTheme`, so without re-providing it here the pages this
     * viewer draws itself - its error page, which reads `MaterialTheme.colorScheme.onBackground`, and
     * its transition page - would be drawn in the default palette on API 26-33 only. It is wrapped the
     * way [ReaderTransitionView] wraps its own Compose content, and kept current through
     * [rememberUpdatedState] so a seed that arrives after the host is created still reaches it.
     */
    @Composable
    private fun WebGpuViewerHost(
        viewer: WebGpuViewer,
        pageColorFilter: ColorFilter?,
        modifier: Modifier,
        seedColor: ComposeColor?,
    ) {
        val paint = remember(pageColorFilter) {
            pageColorFilter?.asAndroidColorFilter()?.let { Paint().apply { colorFilter = it } }
        }
        val currentSeed by rememberUpdatedState(seedColor)
        AndroidView(
            modifier = modifier,
            factory = { context ->
                ComposeView(context).apply {
                    setComposeContent {
                        TachiyomiTheme(seedColor = currentSeed) {
                            viewer.Content(Modifier.fillMaxSize())
                        }
                    }
                }
            },
            update = { view ->
                view.setLayerType(
                    if (paint == null) View.LAYER_TYPE_NONE else View.LAYER_TYPE_HARDWARE,
                    paint,
                )
            },
            onRelease = { view ->
                view.setLayerType(View.LAYER_TYPE_NONE, null)
                view.disposeComposition()
            },
        )
    }
    // KUN <--

    @Composable
    fun AppBars(state: ReaderViewModel.State) {
        val isHttpSource = state.source is HttpSource
        val viewer by viewerFlow.collectAsState()

        val cropBorderPaged by readerPreferences.cropBorders.collectAsState()
        val cropBorderWebtoon by readerPreferences.cropBordersWebtoon.collectAsState()
        // SY -->
        val readingMode = viewModel.getMangaReadingMode()
        val isPagerType = ReadingMode.isPagerType(readingMode)
        val isWebtoon = ReadingMode.WEBTOON.flagValue == readingMode
        val cropBorderContinuousVertical by readerPreferences.cropBordersContinuousVertical.collectAsState()
        val cropEnabled = if (isPagerType) {
            cropBorderPaged
        } else if (isWebtoon) {
            cropBorderWebtoon
        } else {
            cropBorderContinuousVertical
        }
        val readerBottomButtons by remember {
            readerPreferences.readerBottomButtons.changes().map { it.toSet() }
        }.collectAsState(setOf())
        val dualPageSplitPaged by readerPreferences.dualPageSplitPaged.collectAsState()
        // SY <--

        val autoScroll by readerPreferences.autoScroll.collectAsState()
        val playMusic by readerPreferences.playMusic.collectAsState()
        val verticalNavigatorModes by readerPreferences.verticalNavigator.collectAsState()
        val verticalNavigator = verticalNavigatorModes.contains(
            ReadingMode.fromPreference(viewModel.getMangaReadingMode()),
        )
        val verticalNavigatorOnLeft by readerPreferences.verticalNavigatorOnLeft.collectAsState()
        val verticalNavigatorHeight by readerPreferences.verticalNavigatorHeight.collectAsState()

        ReaderAppBars(
            visible = state.menuVisible,

            mangaTitle = state.manga?.title,
            chapterTitle = state.currentChapter?.chapter?.name,
            navigateUp = onBackPressedDispatcher::onBackPressed,
            // KNS --> the title goes back like the arrow, to the screen the reader was opened from
            onClickTopAppBar = onBackPressedDispatcher::onBackPressed,
            // KNS <--
            bookmarked = state.bookmarked,
            onToggleBookmarked = viewModel::toggleChapterBookmark,
            // KNS -->
            bookmarkColor = state.bookmarkColor,
            onBookmarkColorSelected = viewModel::setChapterBookmarkColor,
            // KNS <--
            playMusic = playMusic.takeIf { state.currentChapter?.chapter?.hasMusic == true },
            onTogglePlayMusic = { readerPreferences.playMusic.set(!playMusic) },
            onOpenInWebView = ::openChapterInWebView.takeIf { isHttpSource },
            onOpenInBrowser = ::openChapterInBrowser.takeIf { isHttpSource },
            onShare = ::shareChapter.takeIf { isHttpSource },

            chapterNavigatorType = if (!verticalNavigator) {
                if (viewer is R2LPagerViewer || (viewer as? WebGpuViewer)?.isReversed ?: false) {
                    ChapterNavigatorType.HORIZONTAL_RTL
                } else {
                    ChapterNavigatorType.HORIZONTAL_LTR
                }
            } else {
                if (verticalNavigatorOnLeft) {
                    ChapterNavigatorType.VERTICAL_LEFT
                } else {
                    ChapterNavigatorType.VERTICAL_RIGHT
                }
            },
            verticalNavigatorHeight = verticalNavigatorHeight / 100f,
            onNextChapter = ::loadNextChapter,
            enabledNext = state.viewerChapters?.nextChapter != null,
            onPreviousChapter = ::loadPreviousChapter,
            enabledPrevious = state.viewerChapters?.prevChapter != null,
            currentPage = state.currentPage,
            totalPages = state.totalPages,
            onPageIndexChange = {
                isScrollingThroughPages = true
                moveToPageIndex(it)
            },
            onPageIndexChangeFinished = {
                isScrollingThroughPages = false
            },

            showAutoScrollControls = autoScroll,
            onAutoScrollFaster = { changeAutoScrollInterval(-1) },
            onStartAutoScroll = ::startAutoScroll,
            onAutoScrollSlower = { changeAutoScrollInterval(1) },

            readingMode = ReadingMode.fromPreference(
                viewModel.getMangaReadingMode(resolveDefault = false),
            ),
            onClickReadingMode = viewModel::openReadingModeSelectDialog,
            orientation = ReaderOrientation.fromPreference(
                viewModel.getMangaOrientation(resolveDefault = false),
            ),
            onClickOrientation = viewModel::openOrientationModeSelectDialog,
            cropEnabled = cropEnabled,
            onClickCropBorder = {
                val enabled = viewModel.toggleCropBorders()
                menuToggleToast?.cancel()
                menuToggleToast = toast(if (enabled) MR.strings.on else MR.strings.off)
            },
            onClickSettings = viewModel::openSettingsDialog,
            // SY -->
            onClickRetryAll = ::exhRetryAll,
            onClickBoostPage = ::exhBoostPage,
            currentPageText = state.currentPageText,
            enabledButtons = readerBottomButtons,
            currentReadingMode = ReadingMode.fromPreference(
                viewModel.getMangaReadingMode(resolveDefault = true),
            ),
            dualPageSplitEnabled = dualPageSplitPaged,
            doublePages = state.doublePages,
            onClickChapterList = viewModel::openChapterListDialog,
            onClickPageLayout = {
                if (ReaderPreferences.PageLayout.fromValue(readerPreferences.pageLayout.get()) ==
                    ReaderPreferences.PageLayout.AUTOMATIC
                ) {
                    // KUN --> the viewer is owned by the activity (upstream ca028cb657)
                    (viewer as? PagerViewer)?.let { pagerViewer ->
                        pagerViewer.doublePages = !pagerViewer.doublePages
                        reloadChapters(pagerViewer.doublePages, true)
                    }
                    // KUN <--
                } else {
                    readerPreferences.pageLayout.set(1 - readerPreferences.pageLayout.get())
                }
            },
            onClickShiftPage = ::shiftDoublePages,
            // SY <--
        )
    }

    // KMK -->
    @Composable
    private fun seedColorState(): ComposeColor? {
        val state by viewModel.state.collectAsState()
        return state.manga?.asMangaCover()?.vibrantCoverColor?.let { ComposeColor(it) }
            ?: seedColorStatic()
    }

    private fun seedColorStatic(): ComposeColor? {
        return viewModel.manga?.asMangaCover()?.vibrantCoverColor?.let { ComposeColor(it) }
            ?: intent.extras?.getLong("manga")?.takeIf { it > 0 }
                ?.let { MangaCover.vibrantCoverColorMap[it] }
                ?.let { ComposeColor(it) }
    }
    // KMK <--

    /**
     * Scrolls a screen's height, or turns a page, every [ReaderPreferences.autoScrollInterval] seconds.
     */
    @Composable
    private fun AutoScroll() {
        val viewer by viewerFlow.collectAsState()
        val savedInterval by readerPreferences.autoScrollInterval.collectAsState()
        // SY -->
        val interval = autoScrollIntervalOverride ?: savedInterval.toFloat()
        val smooth by readerPreferences.smoothAutoScroll.collectAsState()
        // SY <--
        val screenHeight = LocalWindowInfo.current.containerSize.height
        LaunchedEffect(viewer, interval, screenHeight, /* SY --> */ smooth, isAutoScrollPaused /* SY <-- */) {
            val current = viewer ?: return@LaunchedEffect
            // SY -->
            if (isAutoScrollPaused) return@LaunchedEffect
            val isGestureInProgress = { (current as? WebtoonViewer)?.isAutoScrollGestureInProgress == true }
            // Jumps at once, so a speed change or resume moves on straight away too, as SY's auto scroll did
            if (current.isScrollable && !smooth) {
                while (true) {
                    if (!isGestureInProgress()) current.moveForward()
                    delay(interval.toDouble().seconds)
                }
            }
            // SY <--
            if (!current.isScrollable) {
                while (true) {
                    delay(interval.toDouble().seconds)
                    current.moveForward()
                }
            }
            // Each frame scrolls by how long it took, so the speed holds at any refresh rate
            var lastFrame = withFrameNanos { it }
            while (true) {
                withFrameNanos { frame ->
                    val seconds = (frame - lastFrame) / NANOS_PER_SECOND
                    // SY -->
                    if (!isGestureInProgress()) current.scrollBy(screenHeight * seconds / interval)
                    // SY <--
                    lastFrame = frame
                }
            }
        }
    }

    private fun startAutoScroll() {
        isAutoScrolling = true
        // SY -->
        isAutoScrollPaused = false
        autoScrollIntervalOverride = null
        // SY <--
        hideMenu()
    }

    // SY -->
    fun toggleAutoScrollPause() {
        if (!isAutoScrolling) return
        isAutoScrollPaused = !isAutoScrollPaused
        showAutoScrollToast(stringResource(if (isAutoScrollPaused) MR.strings.action_pause else MR.strings.action_resume))
    }

    fun startAutoScrollFromGesture() {
        if (isAutoScrolling) return
        startAutoScroll()
        showAutoScrollToast(stringResource(MR.strings.action_start))
    }

    fun stopAutoScrollFromGesture() {
        if (!isAutoScrolling) return
        isAutoScrolling = false
        showAutoScrollToast(stringResource(SYMR.strings.action_stop))
    }

    /**
     * Speeds the current auto scroll up by 10% for each of [steps], or slows it down for negative ones.
     */
    fun changeAutoScrollSpeed(steps: Int) {
        if (!isAutoScrolling || steps == 0) return
        val factor = if (steps > 0) 0.9f else 1.1f
        val interval = autoScrollIntervalOverride ?: readerPreferences.autoScrollInterval.get().toFloat()
        val newInterval = (interval * factor.pow(abs(steps))).coerceIn(0.25f, 9999f)
        autoScrollIntervalOverride = newInterval
        val pattern = if (newInterval < 10f) "%.2fs" else "%.1fs"
        showAutoScrollToast(String.format(Locale.getDefault(), pattern, newInterval))
    }

    private fun showAutoScrollToast(message: String) {
        if (!readerPreferences.autoscrollGestureToastsEnabled.get()) return
        autoScrollToast?.cancel()
        autoScrollToast = toast("${stringResource(SYMR.strings.eh_autoscroll)}: $message")
    }
    // SY <--

    private fun changeAutoScrollInterval(by: Int) {
        val interval = (readerPreferences.autoScrollInterval.get() + by)
            .coerceIn(ReaderPreferences.AUTO_SCROLL_INTERVALS)
        readerPreferences.autoScrollInterval.set(interval)
        val text = if (viewer?.isScrollable == true) {
            MR.plurals.auto_scroll_interval
        } else {
            MR.plurals.auto_flip_interval
        }
        menuToggleToast?.cancel()
        menuToggleToast = toast(pluralStringResource(text, interval, interval))
    }

    // EXH -->
    private fun exhRetryAll() {
        var retried = 0

        viewModel.state.value.viewerChapters
            ?.currChapter
            ?.pages
            ?.forEachIndexed { _, page ->
                var shouldQueuePage = false
                if (page.status is Page.State.Error) {
                    shouldQueuePage = true
                } /*else if (page.status == Page.State.LoadPage ||
                                    page.status == Page.State.DownloadImage) {
                                // Do nothing
                            }*/

                if (shouldQueuePage) {
                    page.status = Page.State.Queue
                } else {
                    return@forEachIndexed
                }

                // If we are using EHentai/ExHentai, get a new image URL
                if (viewModel.source?.isEhBasedSource() == true) {
                    page.imageUrl = null
                }

                val loader = page.chapter.pageLoader
                if (page.index == exhCurrentpage()?.index && loader is HttpPageLoader) {
                    loader.boostPage(page)
                } else {
                    loader?.retryPage(page)
                }

                retried++
            }

        toast(pluralStringResource(SYMR.plurals.eh_retry_toast, retried, retried))
    }

    private fun exhBoostPage() {
        // KUN --> the viewer is owned by the activity (upstream ca028cb657)
        viewer ?: return
        // KUN <--
        val curPage = exhCurrentpage() ?: run {
            toast(SYMR.strings.eh_boost_page_invalid)
            return
        }

        if (curPage.status is Page.State.Error) {
            toast(SYMR.strings.eh_boost_page_errored)
        } else if (curPage.status == Page.State.LoadPage || curPage.status == Page.State.DownloadImage) {
            toast(SYMR.strings.eh_boost_page_downloading)
        } else if (curPage.status == Page.State.Ready) {
            toast(SYMR.strings.eh_boost_page_downloaded)
        } else {
            val loader = (viewModel.state.value.viewerChapters?.currChapter?.pageLoader as? HttpPageLoader)
            if (loader != null) {
                loader.boostPage(curPage)
                toast(SYMR.strings.eh_boost_boosted)
            } else {
                toast(SYMR.strings.eh_boost_invalid_loader)
            }
        }
    }

    private fun exhCurrentpage(): ReaderPage? {
        // KUN --> the viewer is owned by the activity (upstream ca028cb657)
        val currentPage = (((viewer as? PagerViewer)?.currentPage ?: (viewer as? WebtoonViewer)?.currentPage) as? ReaderPage)?.index
        // KUN <--
        return currentPage?.let { viewModel.state.value.viewerChapters?.currChapter?.pages?.getOrNull(it) }
    }

    fun reloadChapters(doublePages: Boolean, force: Boolean = false) {
        // KUN --> the viewer is owned by the activity (upstream ca028cb657)
        val viewer = this.viewer as? PagerViewer ?: return
        // KUN <--
        viewer.updateShifting()
        if (!force && viewer.autoDoublePages) {
            setDoublePageMode(viewer)
        } else {
            viewer.doublePages = doublePages
            viewModel.setDoublePages(viewer.doublePages)
        }
        val currentChapter = viewModel.state.value.currentChapter
        if (doublePages) {
            // If we're moving from singe to double, we want the current page to be the first page
            val currentPage = viewModel.state.value.currentPage
            viewer.shiftDoublePage = (
                currentPage + (currentChapter?.pages?.take(currentPage)?.count { it.fullPage || it.isolatedPage } ?: 0)
                ) % 2 != 0
        }
        viewModel.state.value.viewerChapters?.let {
            viewer.setChaptersInternal(it)
        }
    }

    private fun setDoublePageMode(viewer: PagerViewer) {
        val currentOrientation = resources.configuration.orientation
        // KUN -->
        // A paired holder renders only its first page in split mode, dropping the sibling
        // (upstream 5c77cad303; the guard reads the settings plane, as `PagerConfig` was retired).
        viewer.doublePages = currentOrientation == Configuration.ORIENTATION_LANDSCAPE &&
            !viewer.simplePaged.dualPageSplit
        // KUN <--
        viewModel.setDoublePages(viewer.doublePages)
    }

    private fun shiftDoublePages() {
        // KUN --> the viewer is owned by the activity (upstream ca028cb657)
        val viewer = this.viewer as? PagerViewer ?: return
        // KUN <--
        viewer.shiftDoublePage = !viewer.shiftDoublePage
        viewModel.state.value.viewerChapters?.let {
            viewer.updateShifting()
            viewer.setChaptersInternal(it)
            invalidateOptionsMenu()
        }
    }
    // EXH <--

    /**
     * Sets the visibility of the menu according to [visible].
     */
    private fun setMenuVisibility(visible: Boolean) {
        viewModel.showMenus(visible)
        if (visible) {
            // The end of the last chapter shows it too
            isAutoScrolling = false
            windowInsetsController.show(WindowInsetsCompat.Type.systemBars())
        } else if (readerPreferences.fullscreen.get()) {
            windowInsetsController.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    /**
     * Called from the presenter when a manga is ready. Used to instantiate the appropriate viewer.
     */
    private fun updateViewer() {
        val prevViewer = viewer
        // KUN --> the reading mode the viewer is made from is also the one the tap zones resolve
        // (upstream 00335b2a70), so `settingsViewModel.navigation` matches this viewer.
        val readingMode = viewModel.getMangaReadingMode()
        val newViewer = ReadingMode.toViewer(
            readingMode,
            this,
            // KMK -->
            seedColor = seedColorStatic()?.toArgb(),
            // KMK <--
        )
        // KUN -->
        // Passed rather than read from the preference: `toViewer`'s capability gate may have fallen
        // back from the WebGPU renderer, so only the viewer it actually made says which tap zones
        // apply and which settings page the sheet shows.
        settingsViewModel.setViewerReadingMode(
            ReadingMode.fromPreference(readingMode),
            isWebtoonViewer = newViewer is WebtoonViewer,
            isWebGpuViewer = newViewer is WebGpuViewer,
        )
        // KUN <--

        setOrientation(viewModel.getMangaOrientation())
        // KUN <--

        isAutoScrolling = false
        // Destroy previous viewer if there was one
        prevViewer?.destroy()
        viewerFlow.value = newViewer

        // SY -->
        if (newViewer is PagerViewer) {
            if (ReaderPreferences.PageLayout.fromValue(readerPreferences.pageLayout.get()) ==
                ReaderPreferences.PageLayout.AUTOMATIC
            ) {
                setDoublePageMode(newViewer)
            }
            viewModel.state.value.lastShiftDoubleState?.let { newViewer.shiftDoublePage = it }
        }

        val manga = viewModel.state.value.manga
        val defaultReaderType = manga?.defaultReaderType(
            manga.mangaType(sourceName = viewModel.source?.name),
        )
        if (
            readerPreferences.useAutoWebtoon.get() &&
            (manga?.readingMode?.toInt() ?: ReadingMode.DEFAULT.flagValue) == ReadingMode.DEFAULT.flagValue &&
            defaultReaderType != null &&
            defaultReaderType == ReadingMode.WEBTOON.flagValue &&
            // KNS --> an Auto default follows the source's own suggestion before the tags
            readingMode == ReadingMode.WEBTOON.flagValue
            // KNS <--
        ) {
            readingModeToast?.cancel()
            readingModeToast = toast(SYMR.strings.eh_auto_webtoon_snack)
        } else if (readerPreferences.showReadingMode.get()) {
            // SY <--
            showReadingModeToast(viewModel.getMangaReadingMode())
        }

        // KUN -->
        // R20: the loading chrome shows until the new viewer has chapters. `setChapters` is the only
        // place the flag is cleared and it is driven by the chapters stream, so the chapters the
        // state already holds are handed to the new viewer right here: a manga emission that rebuilds
        // the viewer without re-emitting chapters would otherwise leave the reader spinning behind
        // the loading screen for ever, with no bars and no page indicator.
        isLoadingViewer = true
        viewModel.state.value.viewerChapters?.let(::setChapters)
        // KUN <--
    }

    private fun openChapterInWebView() {
        assistUrl?.let(::openInWebView)
    }

    fun openInWebView(url: String) {
        val manga = viewModel.manga ?: return
        val source = viewModel.getSource() ?: return
        startActivity(WebViewActivity.newIntent(this, url, source.id, manga.title))
    }

    private fun openChapterInBrowser() {
        assistUrl?.let {
            openInBrowser(it.toUri(), forceDefaultBrowser = false)
        }
    }

    private fun shareChapter() {
        assistUrl?.let {
            val intent = it.toUri().toShareIntent(this, type = "text/plain")
            startActivity(intent)
        }
    }

    private fun showReadingModeToast(mode: Int) {
        try {
            val name = stringResource(ReadingMode.fromPreference(mode).stringRes)
            val isAuto = ReadingMode.of(viewModel.manga, readerPreferences.defaultReadingMode.get()) == ReadingMode.AUTO
            readingModeToast?.cancel()
            readingModeToast = toast(if (isAuto) stringResource(MR.strings.auto_reading_mode, name) else name)
        } catch (_: ArrayIndexOutOfBoundsException) {
            logcat(LogPriority.ERROR) { "Unknown reading mode: $mode" }
        }
    }

    /**
     * Called from the presenter whenever a new [viewerChapters] have been set. It delegates the
     * method to the current viewer, but also set the subtitle on the toolbar, and
     * hides or disables the reader prev/next buttons if there's a prev or next chapter
     */
    private fun setChapters(viewerChapters: ViewerChapters) {
        isLoadingViewer = false
        // SY -->
        val state = viewModel.state.value
        if (state.indexChapterToShift != null && state.indexPageToShift != null) {
            viewerChapters.currChapter.pages?.find {
                it.index == state.indexPageToShift && it.chapter.chapter.id == state.indexChapterToShift
            }?.let {
                // KUN --> the viewer is owned by the activity (upstream ca028cb657)
                (viewer as? PagerViewer)?.updateShifting(it)
                // KUN <--
            }
            viewModel.setIndexChapterToShift(null)
            viewModel.setIndexPageToShift(null)
        } else if (state.lastShiftDoubleState != null) {
            val currentChapter = viewerChapters.currChapter
            // KUN --> the viewer is owned by the activity (upstream ca028cb657)
            (viewer as? PagerViewer)?.shiftDoublePage = (
                currentChapter.requestedPage +
                    (
                        currentChapter.pages?.take(currentChapter.requestedPage)
                            ?.count { it.fullPage || it.isolatedPage } ?: 0
                        )
                ) % 2 != 0
            // KUN <--
        }
        // SY <--

        viewer?.setChapters(viewerChapters)

        lifecycleScope.launch(Dispatchers.IO) {
            viewModel.getChapterUrl()?.let { url ->
                assistUrl = url
            }
        }

        // AM (DISCORD) -->
        updateDiscordRPC(exitingReader = false)
        // <-- AM (DISCORD)
    }

    /**
     * Called from the presenter if the initial load couldn't load the pages of the chapter. In
     * this case the activity is closed and a toast is shown to the user.
     */
    private fun setInitialChapterError(error: Throwable) {
        logcat(LogPriority.ERROR, error)
        finish()
        toast(error.message)
    }

    /**
     * Called from the presenter whenever it's loading the next or previous chapter. It shows or
     * dismisses a non-cancellable dialog to prevent user interaction according to the value of
     * [show]. This is only used when the next/previous buttons on the toolbar are clicked; the
     * other cases are handled with chapter transitions on the viewers and chapter preloading.
     */
    private fun setProgressDialog(show: Boolean) {
        if (show) {
            viewModel.showLoadingDialog()
        } else {
            viewModel.closeDialog()
        }
    }

    /**
     * Moves the viewer to the given page [index]. It does nothing if the viewer is null or the
     * page is not found.
     */
    private fun moveToPageIndex(index: Int) {
        val viewer = this.viewer ?: return
        val currentChapter = viewModel.state.value.currentChapter ?: return
        val page = currentChapter.pages?.getOrNull(index) ?: return
        viewer.moveToPage(page)
    }

    /**
     * Tells the presenter to load the next chapter and mark it as active. The progress dialog
     * should be automatically shown.
     */
    private fun loadNextChapter() {
        lifecycleScope.launch {
            viewModel.loadNextChapter()
            moveToPageIndex(0)
        }
    }

    /**
     * Tells the presenter to load the previous chapter and mark it as active. The progress dialog
     * should be automatically shown.
     */
    private fun loadPreviousChapter() {
        lifecycleScope.launch {
            viewModel.loadPreviousChapter()
            moveToPageIndex(0)
        }
    }

    /**
     * Called from the viewer whenever a [page] is marked as active. It updates the values of the
     * bottom menu and delegates the change to the presenter.
     */
    fun onPageSelected(page: ReaderPage, hasExtraPage: Boolean = false) {
        // SY -->
        val currentPageText = if (hasExtraPage) {
            // KUN --> the viewer is owned by the activity (upstream ca028cb657)
            val invertDoublePage = (viewer as? PagerViewer)?.invertDoublePages ?: false
            // KUN <--
            if ((resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_LTR) xor
                invertDoublePage
            ) {
                "${page.number}-${page.number + 1}"
            } else {
                "${page.number + 1}-${page.number}"
            }
        } else {
            "${page.number}"
        }
        // SY <--
        viewModel.onPageSelected(page, /* SY --> */ currentPageText, hasExtraPage /* SY <-- */)
        // KNS --> the chapters of a merged entry come from different sources
        musicPageJob?.cancel()
        musicPageJob = lifecycleScope.launch { musicPlayer.onPageSelected(viewModel.getSource(page.chapter), page) }
        // KNS <--
    }

    /** Called from the viewer when a chapter transition is selected instead of a page. */
    fun onTransitionSelected() {
        // KNS -->
        musicPageJob?.cancel()
        // KNS <--
        musicPlayer.onTransitionSelected()
    }

    /**
     * Called from the viewer whenever a [page] is long clicked. A bottom sheet with a list of
     * actions to perform is shown.
     */
    fun onPageLongTap(page: ReaderPage, /* SY --> */ extraPage: ReaderPage? = null /* SY <-- */) {
        if (page is LockedPage) return
        viewModel.openPageDialog(page, /* SY --> */ extraPage /* SY <-- */)
    }

    /**
     * Called from the viewer when the given [chapter] should be preloaded. It should be called when
     * the viewer is reaching the beginning or end of a chapter or the transition page is active.
     */
    fun requestPreloadChapter(chapter: ReaderChapter) {
        lifecycleScope.launch(Dispatchers.IO) { viewModel.preload(chapter) }
    }

    /**
     * Called from the viewer to toggle the visibility of the menu. It's implemented on the
     * viewer because each one implements its own touch and key events.
     */
    fun toggleMenu() {
        setMenuVisibility(!viewModel.state.value.menuVisible)
    }

    /**
     * Called from the viewer to show the menu.
     */
    fun showMenu() {
        if (!viewModel.state.value.menuVisible) {
            setMenuVisibility(true)
        }
    }

    /**
     * Called from the viewer to hide the menu.
     */
    fun hideMenu() {
        if (viewModel.state.value.menuVisible) {
            setMenuVisibility(false)
        }
    }

    /**
     * Called from the presenter when a page is ready to be shared. It shows Android's default
     * sharing tool.
     */
    fun onShareImageResult(uri: Uri, page: ReaderPage /* SY --> */, secondPage: ReaderPage? = null /* SY <-- */) {
        val manga = viewModel.manga ?: return
        val chapter = page.chapter.chapter

        val intent = uri.toShareIntent(
            context = applicationContext,
            message = // SY -->
            if (secondPage != null) {
                stringResource(
                    SYMR.strings.share_pages_info,
                    manga.title,
                    chapter.name,
                    if (resources.configuration.layoutDirection ==
                        View.LAYOUT_DIRECTION_LTR
                    ) {
                        "${page.number}-${page.number + 1}"
                    } else {
                        "${page.number + 1}-${page.number}"
                    },
                )
            } else {
                // SY <--
                stringResource(MR.strings.share_page_info, manga.title, chapter.name, page.number)
            },
        )
        startActivity(intent)
    }

    private fun onCopyImageResult(uri: Uri) {
        val clipboardManager = applicationContext.getSystemService<ClipboardManager>() ?: return
        val clipData = ClipData.newUri(applicationContext.contentResolver, "", uri)
        clipboardManager.setPrimaryClip(clipData)
    }

    /**
     * Called from the presenter when a page is saved or fails. It shows a message or logs the
     * event depending on the [result].
     */
    private fun onSaveImageResult(result: ReaderViewModel.SaveImageResult) {
        when (result) {
            is ReaderViewModel.SaveImageResult.Success -> {
                toast(MR.strings.picture_saved)
            }
            is ReaderViewModel.SaveImageResult.Error -> {
                logcat(LogPriority.ERROR, result.error)
            }
        }
    }

    /**
     * Called from the presenter when a page is set as cover or fails. It shows a different message
     * depending on the [result].
     */
    private fun onSetAsCoverResult(result: ReaderViewModel.SetAsCoverResult) {
        toast(
            when (result) {
                Success -> MR.strings.cover_updated
                AddToLibraryFirst -> MR.strings.notification_first_add_to_library
                Error -> MR.strings.notification_cover_update_failed
            },
        )
    }

    /**
     * Forces the user preferred [orientation] on the activity.
     */
    private fun setOrientation(orientation: Int) {
        val newOrientation = ReaderOrientation.fromPreference(orientation)
        if (newOrientation.flag != requestedOrientation) {
            requestedOrientation = newOrientation.flag
        }
    }

    // KMK -->
    /**
     * Sets the display profile to [path].
     */
    private fun setDisplayProfile(path: String) {
        val file = UniFile.fromUri(baseContext, path.toUri())
        if (file != null && file.exists()) {
            val inputStream = file.openInputStream()
            val outputStream = ByteArrayOutputStream()
            inputStream.use { input ->
                outputStream.use { output ->
                    input.copyTo(output)
                }
            }
            val data = outputStream.toByteArray()
            SubsamplingScaleImageView.setDisplayProfile(data)
        }
    }
    // KMK <--

    /**
     * Sets the brightness of the screen. Range is [-75, 100].
     * From -75 to -1 a semi-transparent black view is overlaid with the minimum brightness.
     * From 1 to 100 it sets that value as brightness.
     * 0 sets system brightness and hides the overlay.
     */
    private fun setCustomBrightnessValue(value: Int) {
        // Calculate and set reader brightness.
        val readerBrightness = when {
            value > 0 -> {
                value / 100f
            }
            value < 0 -> {
                0.01f
            }
            else -> WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
        window.attributes = window.attributes.apply { screenBrightness = readerBrightness }

        viewModel.setBrightnessOverlayValue(value)
    }

    // KMK -->
    /**
     * Updates the Discord Rich Presence (RPC) status based on the current reader activity.
     *
     * @param exitingReader A boolean flag indicating whether the user is exiting the reader.
     * If true, the Discord RPC status is set to the last used screen.
     * If false, the Discord RPC status is set to the current reader activity, displaying details such as the manga title, chapter number, and chapter title.
     */
    private fun updateDiscordRPC(exitingReader: Boolean) {
        if (!connectionsPreferences.enableDiscordRPC.get()) return

        DiscordRPCService.discordScope.launchIO {
            try {
                if (!exitingReader) {
                    val manga = viewModel.manga ?: return@launchIO
                    val chapter = viewModel.currentChapter ?: return@launchIO

                    DiscordRPCService.setReaderActivity(
                        context = this@ReaderActivity,
                        ReaderData(
                            incognitoMode = viewModel.incognitoMode,
                            mangaId = manga.id,
                            mangaTitle = manga.ogTitle,
                            thumbnailUrl = manga.thumbnailUrl.takeIf { UrlUtils.isOnlineUrl(it) } ?: manga.ogThumbnailUrl,
                            chapterNumber = if (connectionsPreferences.useChapterTitles.get()) {
                                chapter.name
                            } else {
                                chapter.chapterNumber.toString()
                            },
                            startTimestamp = System.currentTimeMillis(),
                        ),
                    )
                } else {
                    with(DiscordRPCService) {
                        setScreen(this@ReaderActivity)
                    }
                }
            } catch (e: Exception) {
                logcat(LogPriority.ERROR) { "Error updating Discord RPC: ${e.message}" }
            }
        }
    }
    // KMK <--
}

// KUN -->
/**
 * The reader's grayscale and inverted colours, for page images only: the SSIV transitions, spinners
 * and error views keep theirs. Null when both are off (upstream 00335b2a70).
 */
private fun viewerColorFilter(grayscale: Boolean, invertedColors: Boolean): ColorFilter? {
    if (!grayscale && !invertedColors) return null
    val matrix = ColorMatrix()
    if (invertedColors) {
        matrix *= ColorMatrix(
            floatArrayOf(
                -1f, 0f, 0f, 0f, 255f,
                0f, -1f, 0f, 0f, 255f,
                0f, 0f, -1f, 0f, 255f,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
    }
    if (grayscale) {
        matrix *= ColorMatrix().apply { setToSaturation(0f) }
    }
    return ColorFilter.colorMatrix(matrix)
}
// KUN <--

private const val NANOS_PER_SECOND = 1_000_000_000f
