package eu.kanade.tachiyomi.ui.main

import android.animation.ValueAnimator
import android.app.SearchManager
import android.app.assist.AssistContent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.core.animation.doOnEnd
import androidx.core.net.toUri
import androidx.core.splashscreen.SplashScreen
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.util.Consumer
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.interpolator.view.animation.LinearOutSlowInInterpolator
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.runtime.result.ResultEventBus
import androidx.navigation3.runtime.result.rememberResultEventBus
import androidx.navigation3.runtime.result.rememberResultEventBusNavEntryDecorator
import dev.zacsweers.metro.Inject
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.connections.service.ConnectionsPreferences
import eu.kanade.domain.source.interactor.GetIncognitoState
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.presentation.components.AppStateBanners
import eu.kanade.presentation.components.DownloadedOnlyBannerBackgroundColor
import eu.kanade.presentation.components.IncognitoModeBannerBackgroundColor
import eu.kanade.presentation.components.IndexingBannerBackgroundColor
import eu.kanade.presentation.components.RestoringBannerBackgroundColor
import eu.kanade.presentation.components.SyncingBannerBackgroundColor
import eu.kanade.presentation.components.UpdatingBannerBackgroundColor
import eu.kanade.presentation.more.AppMigratingScreen
import eu.kanade.presentation.more.settings.screen.ConfigureExhDialog
import eu.kanade.presentation.more.settings.screen.about.WhatsNewDialog
import eu.kanade.presentation.more.settings.screen.about.getReleaseNotes
import eu.kanade.presentation.more.settings.screen.browse.ExtensionStoreDeepLinkEvent
import eu.kanade.presentation.more.settings.screen.data.RestoreBackupScreen
import eu.kanade.presentation.more.settings.screen.openSettings
import eu.kanade.presentation.util.LocalStatusBarBackground
import eu.kanade.presentation.util.StatusBarBackground
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.BackupRestoreStatus
import eu.kanade.tachiyomi.data.LibraryUpdateStatus
import eu.kanade.tachiyomi.data.SyncStatus
import eu.kanade.tachiyomi.data.backup.create.BackupCreateWorker
import eu.kanade.tachiyomi.data.coil.MangaCoverMetadata
import eu.kanade.tachiyomi.data.connections.discord.DiscordRPCService
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.library.LibraryUpdateWorker
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.updater.AppUpdateJob
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.ui.base.activity.BaseActivity
import eu.kanade.tachiyomi.ui.base.delegate.applyCompatSplashTheme
import eu.kanade.tachiyomi.ui.base.delegate.keepSplashThemePersisted
import eu.kanade.tachiyomi.ui.base.place.PlaceStore
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.browse.source.feed.SourceFeedScreen
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.deeplink.DeepLinkScreen
import eu.kanade.tachiyomi.ui.home.TabEvent
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.more.NewUpdateScreen
import eu.kanade.tachiyomi.ui.more.OnboardingScreen
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.util.system.dpToPx
import eu.kanade.tachiyomi.util.system.isBenchmarkBuildType
import eu.kanade.tachiyomi.util.system.isDebugBuildType
import eu.kanade.tachiyomi.util.system.isNavigationBarNeedsScrim
import eu.kanade.tachiyomi.util.system.isNightlyBuildType
import eu.kanade.tachiyomi.util.system.isReleaseBuildType
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.updaterEnabled
import eu.kanade.tachiyomi.util.view.setComposeContent
import exh.debug.DebugToggles
import exh.eh.EHentaiUpdateWorker
import exh.log.DebugModeOverlay
import exh.source.ExhPreferences
import komikun.migration.AppMigrationGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import mihon.app.di.AppGraph
import mihon.app.di.appGraph
import mihon.core.metro.metroGraph
import mihon.core.migration.Migrator.scope
import mihon.core.navigation.AssistContentManager
import mihon.core.navigation.BrowseSourceRoute
import mihon.core.navigation.DeepLinkRoute
import mihon.core.navigation.ExtensionStoresRoute
import mihon.core.navigation.GlobalSearchRoute
import mihon.core.navigation.HomeRoute
import mihon.core.navigation.LocalAssistContentManager
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.MangaRoute
import mihon.core.navigation.Navigator
import mihon.core.navigation.NavigatorDisplay
import mihon.core.navigation.NewUpdateRoute
import mihon.core.navigation.OnboardingRoute
import mihon.core.navigation.RestoreBackupRoute
import mihon.core.navigation.SourceFeedRoute
import mihon.core.navigation.TrackInfoDialogRoute
import mihon.core.navigation.WhatsNewRoute
import mihon.core.navigation.appEntries
import mihon.core.navigation.predictiveBackPop
import mihon.core.navigation.rememberNavigator
import mihon.core.navigation.rememberOverlaySheetSceneStrategy
import mihon.core.navigation.rememberPredictiveBackNavEntryDecorator
import mihon.core.navigation.rememberTwoPaneSettingsSceneStrategy
import mihon.data.cache.ChapterCache
import mihon.domain.database.repository.DatabaseRepository
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.OpenInNew
import mihon.icons.materialsymbols.roundedfilled.VolunteerActivism
import mihon.presentation.core.util.isTabletUi
import soup.compose.material.motion.animation.materialSharedAxisX
import soup.compose.material.motion.animation.rememberSlideDistance
import tachiyomi.core.common.Constants
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.backup.service.BackupPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.release.interactor.GetApplicationRelease
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.util.collectAsState
import java.util.LinkedList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeSource
import kotlin.time.times

class MainActivity : BaseActivity() {

    private val graph: AppGraph by lazy { metroGraph() }

    // SY -->
    @Inject private lateinit var exhPreferences: ExhPreferences
    // SY <--

    // KMK -->
    @Inject private lateinit var backupPreferences: BackupPreferences

    @Inject private lateinit var syncPreferences: SyncPreferences

    @Inject private lateinit var backupRestoreStatus: BackupRestoreStatus

    @Inject private lateinit var syncStatus: SyncStatus

    @Inject private lateinit var libraryUpdateStatus: LibraryUpdateStatus
    // KMK <--

    @Inject private lateinit var libraryPreferences: LibraryPreferences

    @Inject private lateinit var preferences: BasePreferences

    @Inject private lateinit var downloadCache: DownloadCache

    @Inject private lateinit var chapterCache: ChapterCache

    @Inject private lateinit var databaseRepository: DatabaseRepository

    // KUN -->
    // Komikku reads the migration result for the "What's new" dialog; the gate writes it before
    // `isMigrating` flips so the gated composition always sees the final value, and always clears
    // the flag even when the await fails or the Activity is recreated.
    private val appMigrationGate = AppMigrationGate()
    private val isAppMigrating = appMigrationGate.isMigrating
    // KUN <--

    @Inject private lateinit var getIncognitoState: GetIncognitoState

    @Inject private lateinit var extensionManager: ExtensionManager

    // KUN -->
    @Inject private lateinit var preferenceStore: PreferenceStore

    // KUN <--

    // To be checked by splash screen. If true then splash screen will be removed.
    var ready = false

    private var navigator: Navigator? = null

    // AM (CONNECTIONS) -->
    @Inject private lateinit var connectionsPreferences: ConnectionsPreferences
    // <-- AM (CONNECTIONS)

    private val assistContentManager = AssistContentManager()

    init {
        registerSecureActivity(this)
    }

    // SY -->
    // Idle-until-urgent
    private var firstPaint = false
    private val iuuQueue = LinkedList<() -> Unit>()

    private fun initWhenIdle(task: () -> Unit) {
        // Avoid sync issues by enforcing main thread
        if (Looper.myLooper() != Looper.getMainLooper()) {
            throw IllegalStateException("Can only be called on main thread!")
        }

        if (firstPaint) {
            task()
        } else {
            iuuQueue += task
        }
    }

    private var runExhConfigureDialog by mutableStateOf(false)
    // SY <--

    override fun onCreate(savedInstanceState: Bundle?) {
        graph.inject(this)
        val isLaunch = savedInstanceState == null

        // KNS -->
        if (isLaunch) applyCompatSplashTheme()
        // KNS <--

        // Prevent splash screen showing up on configuration changes
        val splashScreen = if (isLaunch) installSplashScreen() else null

        // KNS -->
        // Android lost the task, e.g. to the phone's battery manager: go on from the copy on disk. Anything but a
        // plain launch asks for a screen of its own.
        val restoredPlace = if (isLaunch && isTaskRoot && intent.isPlainLaunch()) PlaceStore.takeMain(this) else null
        val restoredReader = if (restoredPlace != null) PlaceStore.takeReader(this) else null
        super.onCreate(savedInstanceState ?: restoredPlace)
        // KNS <--

        // KNS -->
        keepSplashThemePersisted()
        // KNS <--

        lifecycleScope.launch {
            // KUN -->
            // Keep the migration result while letting the app draw the migrating screen instead of
            // blocking the main thread. The gate awaits the app-scoped migration result (releasing
            // it once this Activity saw it), logs failures and always resets the migrating flag;
            // a recreated Activity awaits the same in-flight result instead of dropping the screen.
            appMigrationGate.await(isLaunch)
            // KUN <--
        }

        // KUN -->
        // Uncaught on purpose: a failed database migration otherwise leaves the migrating screen up for good,
        // while the crash screen tells what went wrong and lets the logs be shared. The open itself runs on
        // the app scope in DatabaseRepositoryImpl, so a recreated Activity awaits the same attempt and a
        // failure clears the migrating flag before surfacing here; there is no automatic retry — a later
        // awaitOpen() call starts a new attempt.
        lifecycleScope.launch { databaseRepository.awaitOpen() }
        // KUN <--

        // Do not let the launcher create a new activity http://stackoverflow.com/questions/16283079
        if (!isTaskRoot) {
            finish()
            return
        }

        // SY -->
        @Suppress("KotlinConstantConditions")
        val hasDebugOverlay = (isDebugBuildType || BuildConfig.BUILD_TYPE == "releaseTest")
        // SY <--

        setComposeContent {
            val appMigrating by isAppMigrating.collectAsState()
            val databaseMigrating by databaseRepository.isMigrating.collectAsState()
            val migrating = appMigrating || databaseMigrating
            var migratingSince by remember { mutableStateOf(if (migrating) TimeSource.Monotonic.markNow() else null) }
            LaunchedEffect(migrating) {
                val since = migratingSince
                if (migrating) {
                    if (since == null) migratingSince = TimeSource.Monotonic.markNow()
                } else if (since != null) {
                    // A migration that finishes right away would otherwise only flash the screen
                    delay(MIGRATING_SCREEN_MIN_DURATION - since.elapsedNow())
                    migratingSince = null
                }
            }
            if (migrating || migratingSince != null) {
                AppMigratingScreen()
                // Release the splash screen so the reason for the wait shows
                LaunchedEffect(Unit) { ready = true }
                return@setComposeContent
            }

            val context = LocalContext.current

            var incognito by remember { mutableStateOf(false) }
            val downloadOnly by preferences.downloadedOnly.collectAsState()
            val indexing by downloadCache.isInitializing.collectAsState()
            // KMK -->
            val restoringState by backupRestoreStatus.isRunning.collectAsState()
            val syncingState by syncStatus.isRunning.collectAsState()
            val updatingState by libraryUpdateStatus.isRunning.collectAsState()
            val restoringProgressBanner by backupPreferences.showRestoringProgressBanner.collectAsState()
            val syncingProgressBanner by syncPreferences.showSyncingProgressBanner.collectAsState()
            val updatingProgressBanner by libraryPreferences.showUpdatingProgressBanner.collectAsState()
            val restoring = restoringState && restoringProgressBanner
            val syncing = syncingState && syncingProgressBanner
            val updating = updatingState && updatingProgressBanner
            val restoringProgress by backupRestoreStatus.progress.collectAsState()
            val syncingProgress by syncStatus.progress.collectAsState()
            val updatingProgress by libraryUpdateStatus.progress.collectAsState()
            // KMK <--

            val isSystemInDarkTheme = isSystemInDarkTheme()
            val statusBarBackground = remember { StatusBarBackground() }
            val statusBarBackgroundColor = when {
                // KMK -->
                updating -> UpdatingBannerBackgroundColor
                syncing -> SyncingBannerBackgroundColor
                restoring -> RestoringBannerBackgroundColor
                // KMK <--
                indexing -> IndexingBannerBackgroundColor
                downloadOnly -> DownloadedOnlyBannerBackgroundColor
                incognito -> IncognitoModeBannerBackgroundColor
                else -> statusBarBackground.color ?: MaterialTheme.colorScheme.surface
            }
            SideEffect(isSystemInDarkTheme, statusBarBackgroundColor) {
                // Draw edge-to-edge and set system bars color to transparent
                val lightStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.BLACK)
                val darkStyle = SystemBarStyle.dark(Color.TRANSPARENT)
                enableEdgeToEdge(
                    statusBarStyle = if (statusBarBackgroundColor.luminance() > 0.18f) lightStyle else darkStyle,
                    navigationBarStyle = if (isSystemInDarkTheme) darkStyle else lightStyle,
                )
            }

            val navigator = rememberNavigator(HomeRoute)
            val twoPaneStrategy = rememberTwoPaneSettingsSceneStrategy<NavKey>()
            val overlaySheetSceneStrategy = rememberOverlaySheetSceneStrategy<NavKey>()
            val resultEventBus = rememberResultEventBus()
            val resultEventBusNavEntryDecorator = rememberResultEventBusNavEntryDecorator<NavKey>(
                resultEventBus = resultEventBus,
            )

            CompositionLocalProvider(
                LocalNavigator provides navigator,
                LocalAssistContentManager provides assistContentManager,
                LocalStatusBarBackground provides statusBarBackground,
            ) {
                LaunchedEffect(navigator) {
                    this@MainActivity.navigator = navigator

                    if (isLaunch) {
                        // Set start screen
                        handleIntentAction(intent, navigator, resultEventBus)

                        // Reset Incognito Mode on relaunch
                        // KNS --> but not when going on from where the app was
                        if (restoredPlace == null) {
                            preferences.incognitoMode.set(false)
                        } else {
                            // Only the tabs report being ready, and another screen may be open
                            ready = true
                            // The update it offered may be the one that closed the app. Checked again below
                            if (navigator.current is NewUpdateRoute) navigator.pop()
                            restoredReader?.let {
                                startActivity(
                                    ReaderActivity.newIntent(this@MainActivity, it.mangaId, it.chapterId, it.page),
                                )
                            }
                        }
                        // KNS <--

                        // SY -->
                        initWhenIdle {
                            // Upload settings
                            if (exhPreferences.enableExhentai.get() &&
                                exhPreferences.exhShowSettingsUploadWarning.get()
                            ) {
                                runExhConfigureDialog = true
                            }
                            // Scheduler uploader job if required

                            EHentaiUpdateWorker.scheduleBackground(this@MainActivity)
                        }
                        // SY <--
                    }
                }
                val currentRoute = navigator.current
                LaunchedEffect(currentRoute) {
                    (
                        (currentRoute as? BrowseSourceRoute)?.sourceId
                            // KMK -->
                            ?: (currentRoute as? SourceFeedRoute)?.sourceId
                        // KMK <--
                        )
                        .let(getIncognitoState::subscribe)
                        .collectLatest { incognito = it }
                }

                val scaffoldInsets = WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal)
                Scaffold(
                    topBar = {
                        AppStateBanners(
                            downloadedOnlyMode = downloadOnly,
                            incognitoMode = incognito,
                            indexing = indexing,
                            // KMK -->
                            restoring = restoring,
                            syncing = syncing,
                            updating = updating,
                            progress = updatingProgress.takeIf { updating }
                                ?: syncingProgress.takeIf { syncing }
                                ?: restoringProgress.takeIf { restoring },
                            // KMK <--
                            modifier = Modifier.windowInsetsPadding(scaffoldInsets),
                        )
                    },
                    contentWindowInsets = scaffoldInsets,
                ) { contentPadding ->
                    // Consume insets already used by app state banners
                    Box {
                        val slideDistance = rememberSlideDistance()
                        NavigatorDisplay(
                            navigator = navigator,
                            sceneStrategies = listOf(twoPaneStrategy, overlaySheetSceneStrategy),
                            transitionSpec = { materialSharedAxisX(forward = true, slideDistance = slideDistance) },
                            popTransitionSpec = { materialSharedAxisX(forward = false, slideDistance = slideDistance) },
                            predictivePopTransitionSpec = { predictiveBackPop() },
                            entryDecorators = listOf(
                                rememberSaveableStateHolderNavEntryDecorator(),
                                rememberViewModelStoreNavEntryDecorator(),
                                resultEventBusNavEntryDecorator,
                                rememberPredictiveBackNavEntryDecorator(navigator),
                            ),
                            entryProvider = entryProvider {
                                appEntries()
                            },
                            modifier = Modifier
                                .padding(contentPadding)
                                .consumeWindowInsets(contentPadding),
                        )

                        // Draw navigation bar scrim when needed
                        if (remember { isNavigationBarNeedsScrim() }) {
                            Spacer(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .windowInsetsBottomHeight(WindowInsets.navigationBars)
                                    .alpha(0.8f)
                                    .background(MaterialTheme.colorScheme.surfaceContainer),
                            )
                        }
                    }
                }

                // Pop source-related routes when incognito mode is turned off
                LaunchedEffect(Unit) {
                    preferences.incognitoMode.changes()
                        .drop(1)
                        .filter { !it }
                        .onEach {
                            val currentRoute = navigator.current
                            if (currentRoute is BrowseSourceRoute ||
                                (currentRoute is MangaRoute && currentRoute.fromSource)
                            ) {
                                navigator.popToRoot()
                            }
                        }
                        .launchIn(this)

                    // AM (DISCORD) -->
                    connectionsPreferences.enableDiscordRPC.changes()
                        .drop(1)
                        .onEach {
                            if (it) {
                                DiscordRPCService.start(this@MainActivity.applicationContext)
                            } else {
                                DiscordRPCService.stop(this@MainActivity.applicationContext, 0L)
                            }
                        }.launchIn(this)

                    connectionsPreferences.discordRPCStatus.changes()
                        .drop(1)
                        .onEach {
                            with(DiscordRPCService) {
                                discordScope.launchIO {
                                    restart(this@MainActivity.applicationContext)
                                }
                            }
                        }.launchIn(this)
                    // <-- AM (DISCORD)
                }

                HandleOnNewIntent(
                    context = context,
                    navigator = navigator,
                    resultEventBus = resultEventBus,
                )

                // KMK -->
                RearmJobs()
                // KMK <--
                if (!isBenchmarkBuildType) {
                    if (isLaunch) CheckForUpdates()
                    // KUN -->
                    // KUN <--
                    ShowOnboarding()
                }
            }

            // SY -->
            if (hasDebugOverlay) {
                val isDebugOverlayEnabled by remember {
                    DebugToggles.ENABLE_DEBUG_OVERLAY.asPref(lifecycleScope)
                }
                if (isDebugOverlayEnabled) {
                    DebugModeOverlay()
                }
            }
            // SY <--

            // KMK -->
            val previewLastVersion = preferenceStore.getInt(
                Preference.appStateKey("preview_last_version_code"),
                0,
            )
            val previewCurrentVersion = BuildConfig.COMMIT_COUNT.toInt()
            var isCheckingWhatsNew by remember { mutableStateOf(false) }
            // KMK <--

            var showChangelog by remember {
                mutableStateOf(
                    // KMK -->
                    // KUN -->
                    (isReleaseBuildType && appMigrationGate.didMigration) ||
                        (isNightlyBuildType && previewCurrentVersion > previewLastVersion.get()),
                    // KUN <--
                    // KMK <--
                )
            }
            if (showChangelog) {
                // KMK -->
                WhatsNewDialog(
                    onDismissRequest = { showChangelog = false },
                    onOpenWhatsNew = {
                        showChangelog = false
                        if (!isCheckingWhatsNew) {
                            scope.launch {
                                isCheckingWhatsNew = true

                                getReleaseNotes(
                                    context = context,
                                    onAvailableUpdate = { result ->
                                        navigator?.push(
                                            WhatsNewRoute(
                                                currentVersion = BuildConfig.VERSION_NAME,
                                                versionName = result.release.version,
                                                changelogInfo = result.release.info,
                                                releaseLink = result.release.releaseLink,
                                            ),
                                        )
                                    },
                                    onFinish = {
                                        isCheckingWhatsNew = false
                                    },
                                )
                            }
                        }
                    },
                )
                // KMK <--
            }
            // KMK -->
            previewLastVersion.set(previewCurrentVersion)
            // KMK <--

            // SY -->
            ConfigureExhDialog(run = runExhConfigureDialog, onRunning = { runExhConfigureDialog = false })
            // SY <--
            // KNS -->
            eu.kanade.presentation.components.CloudflareChallengeDialog(this@MainActivity)
            // KNS <--
        }

        val startTime = TimeSource.Monotonic.markNow()
        splashScreen?.setKeepOnScreenCondition {
            val elapsed = startTime.elapsedNow()
            elapsed <= SPLASH_MIN_DURATION || (!ready && elapsed <= SPLASH_MAX_DURATION)
        }
        setSplashScreenExitAnimation(splashScreen)

        if (isLaunch && libraryPreferences.autoClearChapterCache.get()) {
            lifecycleScope.launch { chapterCache.clear() }
        }
    }

    // KMK -->
    override fun onPause() {
        super.onPause()
        MangaCoverMetadata.savePrefs(libraryPreferences)
        // KNS -->
        eu.kanade.tachiyomi.network.interceptor.CloudflareChallengeCoordinator.onHostPaused(this)
        // KNS <--
    }
    // KMK <--

    // KNS -->
    override fun onResume() {
        super.onResume()
        // On screen again, so the copies from the last time in the background are out of date
        PlaceStore.clearAll(this)
        eu.kanade.tachiyomi.network.interceptor.CloudflareChallengeCoordinator.onHostResumed(this)
    }
    // KNS <--

    // KNS -->
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!isFinishing && !isChangingConfigurations) PlaceStore.saveMain(this, outState)
    }

    override fun onDestroy() {
        if (isFinishing && isTaskRoot) PlaceStore.clearAll(this)
        super.onDestroy()
    }

    private fun Intent.isPlainLaunch() = action == Intent.ACTION_MAIN && hasCategory(Intent.CATEGORY_LAUNCHER)
    // KNS <--

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Setting the attributes again after the window is added clears
        // PRIVATE_FLAG_APP_PROGRESS_GENERATION_ALLOWED. Android sets it on every activity window to
        // tell SystemUI that the app works out back gesture progress from its own touches, so
        // SystemUI sends none.
        //
        // On ColorOS 17 the app can't do that. ColorOS keeps touches at the screen edges for its
        // own gesture detection, so neither side produces any progress and the predictive back
        // animation doesn't follow the finger. With the flag gone, SystemUI tracks the finger and
        // sends the progress itself.
        window.attributes = window.attributes
    }
    override fun onProvideAssistContent(outContent: AssistContent) {
        super.onProvideAssistContent(outContent)
        val navigator = navigator ?: return
        val route = navigator.routes.lastOrNull { it !is TrackInfoDialogRoute } ?: return
        assistContentManager.urlFor(route, navigator.routes)?.let { outContent.webUri = it.toUri() }
    }

    override fun reportFullyDrawn() {
        try {
            super.reportFullyDrawn()
        } catch (e: SecurityException) {
            // Some Samsung Android 9 to 11 builds deny the platform's fully drawn broadcast
            // and the report only feeds startup metrics, so it shouldn't crash the app
            logcat(LogPriority.WARN, e)
        }
    }

    @Composable
    private fun HandleOnNewIntent(
        context: Context,
        navigator: Navigator,
        resultEventBus: ResultEventBus,
    ) {
        LaunchedEffect(Unit) {
            callbackFlow {
                val componentActivity = context as ComponentActivity
                val consumer = Consumer<Intent> { trySend(it) }
                componentActivity.addOnNewIntentListener(consumer)
                awaitClose { componentActivity.removeOnNewIntentListener(consumer) }
            }
                .collectLatest {
                    handleIntentAction(it, navigator, resultEventBus)
                }
        }
    }

    // KMK -->
    @Composable
    private fun RearmJobs() {
        val context = LocalContext.current

        LaunchedEffect(Unit) {
            launchIO {
                try {
                    if (!LibraryUpdateWorker.isPeriodicUpdateScheduled(context)) {
                        LibraryUpdateWorker.setupTask(context)
                    }
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR, e)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            context,
                            stringResource(KMR.strings.job_failed_schedule_update_check, stringResource(MR.strings.unknown_error)),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
                try {
                    if (!BackupCreateWorker.isPeriodicBackupScheduled(context)) {
                        BackupCreateWorker.setupTask(context)
                    }
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR, e)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            context,
                            stringResource(KMR.strings.job_failed_schedule_backup_check, stringResource(MR.strings.unknown_error)),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }
        }
    }
    // KMK <--

    @Composable
    private fun CheckForUpdates() {
        val context = LocalContext.current
        val navigator = LocalNavigator.current

        // App updates
        LaunchedEffect(Unit) {
            // KMK -->
            // setupTask() also cancels a worker left behind by an earlier build when the
            // updater is disabled for this build type.
            AppUpdateJob.setupTask(context)
            // KMK <--
            if (!updaterEnabled) return@LaunchedEffect
            var lastCheck: Long? = null
            // The app can stay open for days now, so a cold start alone rarely checks.
            // Elapsed realtime keeps counting while the device sleeps, unlike the monotonic clock.
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    lastCheck?.let {
                        delay(it + APP_UPDATE_CHECK_INTERVAL.inWholeMilliseconds - SystemClock.elapsedRealtime())
                    }
                    lastCheck = SystemClock.elapsedRealtime()
                    try {
                        val result = context.appGraph.updateChecker.checkForUpdate(context)
                        if (
                            result is GetApplicationRelease.Result.NewUpdate &&
                            result.release.version != preferences.skippedAppUpdate.get() &&
                            navigator.routes.none { it is NewUpdateRoute }
                        ) {
                            val updateRoute = NewUpdateRoute(
                                versionName = result.release.version,
                                changelogInfo = result.release.info,
                                releaseLink = result.release.releaseLink,
                                downloadLink = result.release.downloadLink,
                                // KUN -->
                                digest = result.release.digest,
                                // KUN <--
                            )
                            navigator.push(updateRoute)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logcat(LogPriority.ERROR, e)
                    }
                }
            }
        }

        // Extensions updates
        LaunchedEffect(Unit) {
            try {
                extensionManager.checkForUpdates()
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e)
            }
        }
    }

    @Composable
    private fun ShowOnboarding() {
        val navigator = LocalNavigator.current

        LaunchedEffect(Unit) {
            if (!preferences.shownOnboardingFlow.get() && OnboardingRoute !in navigator.routes) {
                navigator.push(OnboardingRoute)
            }
        }
    }

    /* KNS --> Parent-only dictionary/OCR runtime is not part of this fork.
    // KUN -->
    /**
     * Resumes work that was already queued: the queue metadata is maintained even while the
     * dictionaries/OCR switch is off, so a task promoted (or queued) earlier may still be `PENDING`.
     *
     * Starts a run only when the switch is **on** *and* the persisted queue actually holds runnable
     * work, so a cold start or rotation does not raise the worker's foreground notification for an
     * empty, error-only or waiting-download queue — and a resume still happens the moment the switch
     * is turned on with work waiting (and at launch when such work is persisted).
     */
    @Composable
    private fun ResumeOcrQueue() {
        val context = LocalContext.current
        val enabled by dictionaryOcrPreferences.enabled.collectAsState()

        // Re-read on every switch flip: that is the transition that may have left work waiting.
        LaunchedEffect(enabled) {
            // Off means no run and the persisted queue is not even read: the probe deserialises the
            // whole queue JSON, so it is gated behind the same switch the run itself is.
            if (!OcrRuntimePolicy.shouldRunQueue(enabled)) return@LaunchedEffect
            // Off the main thread: answering this deserialises the persisted queue JSON, and doing
            // that during composition would stall the first frame.
            val runnableWork = withContext(Dispatchers.IO) { ocrQueueWorkProbe.hasRunnableWork() }
            // A batch must not run on models that are not the selected release: every release ships
            // identically named files, so an upgrade across a detector change would OCR the first
            // batch with the previous detector and mark it COMPLETED, and nothing re-runs those
            // chapters. Same reason for `Dispatchers.IO` (a marker read plus a few `stat`s); it never
            // downloads — `MigrateOcrModels` installs the selected release and starts the run then.
            val modelsReady = withContext(Dispatchers.IO) {
                context.appGraph.modelDownloader.isPaddleDownloaded
            }
            if (OcrRuntimePolicy.shouldResumeQueue(enabled, runnableWork, modelsReady)) {
                OcrWorker.start(context)
            }
        }
    }
    // KUN <--

    // KUN -->
    /**
     * One-shot **upgrade migration** for the OCR model selection.
     *
     * Nothing used to notice that the models on disk were installed for a different release: the
     * readiness gate found it, but only the Settings status row read that, and the download was only
     * ever triggered by a tap in Settings. So an install that upgraded across the detector change kept
     * running the SFX detector under a dialogue selection, silently.
     *
     * `OcrRuntimePolicy.shouldMigrateModels` is the whole decision (see its KDoc): off, already
     * installed, or a fresh install with nothing to migrate all mean "do nothing". Only a superseded
     * or unidentifiable install with the feature already on reaches the downloader, which is the same
     * graph-scoped singleton the Settings row drives — so its progress and its failure reason show up
     * there without a second surface.
     *
     * Runs off the main thread (both probes are I/O: a one-line marker read and a few `stat`s), never
     * blocks startup, and happens **once per process**: a rotation must not start another check. A
     * failed migration stays retryable from the OCR settings status row.
     */
    @Composable
    private fun MigrateOcrModels() {
        val context = LocalContext.current
        val enabled by dictionaryOcrPreferences.enabled.collectAsState()

        LaunchedEffect(enabled) {
            if (!OcrRuntimePolicy.shouldRunQueue(enabled)) return@LaunchedEffect
            if (!modelMigrationChecked.compareAndSet(false, true)) return@LaunchedEffect
            val modelDownloader = context.appGraph.modelDownloader
            val migrate = withContext(Dispatchers.IO) {
                OcrRuntimePolicy.shouldMigrateModels(
                    enabled = enabled,
                    installedRelease = modelDownloader.installedRelease,
                    modelFilesPresent = modelDownloader.hasAnyInstalledModelFiles,
                    selectedRelease = modelDownloader.selectedRelease,
                )
            }
            if (!migrate) return@LaunchedEffect
            logcat(LogPriority.INFO) {
                "OCR: installing ${modelDownloader.selectedRelease}; the models on disk are a superseded install"
            }
            modelDownloader.triggerPaddleDownload()
            // Not silent: if the migration fails, say so with the message the OCR settings status row
            // already uses for the same state, instead of leaving the reader quietly OCR-less. A still
            // running download reports its progress in Settings, so it needs no notice here.
            val terminal = withTimeoutOrNull(MIGRATION_NOTICE_TIMEOUT_MS) {
                modelDownloader.state.first {
                    it is ModelDownloadState.Completed || it is ModelDownloadState.Failed
                }
            }
            if (terminal is ModelDownloadState.Failed) context.toast(KMR.strings.ocr_not_ready)
            // The selected release is installed now, so a queue that `ResumeOcrQueue` declined for
            // want of it must not wait for the next launch: kick the run. Nothing runs on a queue
            // without runnable work — `doWork` re-applies every gate before it touches anything.
            if (terminal is ModelDownloadState.Completed) OcrWorker.start(context)
        }
    }
    // KUN <--
    KNS <-- */

    /**
     * Sets custom splash screen exit animation on devices prior to Android 12.
     *
     * When custom animation is used, status and navigation bar color will be set to transparent and will be restored
     * after the animation is finished.
     */
    @Suppress("Deprecation")
    private fun setSplashScreenExitAnimation(splashScreen: SplashScreen?) {
        val root = findViewById<View>(android.R.id.content)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && splashScreen != null) {
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT

            splashScreen.setOnExitAnimationListener { splashProvider ->
                // For some reason the SplashScreen applies (incorrect) Y translation to the iconView
                splashProvider.iconView.translationY = 0F

                val activityAnim = ValueAnimator.ofFloat(1F, 0F).apply {
                    interpolator = LinearOutSlowInInterpolator()
                    duration = SPLASH_EXIT_ANIM_DURATION
                    addUpdateListener { va ->
                        val value = va.animatedValue as Float
                        root.translationY = value * 16.dpToPx
                    }
                }

                val splashAnim = ValueAnimator.ofFloat(1F, 0F).apply {
                    interpolator = FastOutSlowInInterpolator()
                    duration = SPLASH_EXIT_ANIM_DURATION
                    addUpdateListener { va ->
                        val value = va.animatedValue as Float
                        splashProvider.view.alpha = value
                    }
                    doOnEnd {
                        splashProvider.remove()
                    }
                }

                activityAnim.start()
                splashAnim.start()
            }
        }
    }

    private fun handleIntentAction(
        intent: Intent,
        navigator: Navigator,
        resultEventBus: ResultEventBus,
    ): Boolean {
        val notificationId = intent.getIntExtra("notificationId", -1)
        if (notificationId > -1) {
            NotificationReceiver.dismissNotification(
                applicationContext,
                notificationId,
                intent.getIntExtra("groupId", 0),
            )
        }

        val tabToOpen = when (intent.action) {
            Constants.SHORTCUT_LIBRARY -> TabEvent.Library()
            Constants.SHORTCUT_MANGA -> {
                val idToOpen = intent.extras?.getLong(Constants.MANGA_EXTRA) ?: return false
                navigator.popToRoot()
                TabEvent.Library(idToOpen)
            }
            Constants.SHORTCUT_UPDATES -> TabEvent.Updates
            Constants.SHORTCUT_HISTORY -> TabEvent.History
            Constants.SHORTCUT_SOURCES -> TabEvent.Browse(false)
            Constants.SHORTCUT_EXTENSIONS -> TabEvent.Browse(true)
            Constants.SHORTCUT_DOWNLOADS -> {
                navigator.popToRoot()
                TabEvent.More(toDownloads = true)
            }
            // KMK -->
            Constants.SHORTCUT_LIBRARY_UPDATE_ERRORS -> {
                navigator.popToRoot()
                TabEvent.More(toDownloads = false, toLibraryUpdateErrors = true)
            }
            Constants.SHORTCUT_MANGADEX_SETTINGS -> {
                navigator.popToRoot()
                TabEvent.More(toDownloads = false, toMangadexSettings = true)
            }
            // KMK <--
            Intent.ACTION_APPLICATION_PREFERENCES -> {
                navigator.popToRoot()
                navigator.openSettings(twoPane = resources.configuration.isTabletUi())
                null
            }
            Intent.ACTION_SEARCH, Intent.ACTION_SEND, "com.google.android.gms.actions.SEARCH_ACTION" -> {
                // If the intent match the "standard" Android search intent
                // or the Google-specific search intent (triggered by saying or typing "search *query* on *Tachiyomi*" in Google Search/Google Assistant)

                // Get the search query provided in extras, and if not null, perform a global search with it.
                val query = intent.getStringExtra(SearchManager.QUERY) ?: intent.getStringExtra(Intent.EXTRA_TEXT)
                if (!query.isNullOrEmpty()) {
                    navigator.replaceAll(DeepLinkRoute(query))
                }
                null
            }
            INTENT_SEARCH -> {
                val query = intent.getStringExtra(INTENT_SEARCH_QUERY)
                if (!query.isNullOrEmpty()) {
                    val filter = intent.getStringExtra(INTENT_SEARCH_FILTER)
                    navigator.replaceAll(GlobalSearchRoute(query, filter))
                }
                null
            }
            Intent.ACTION_VIEW -> {
                // Handling opening of backup files
                if (intent.data.toString().endsWith(".tachibk")) {
                    navigator.replaceAll(RestoreBackupRoute(intent.data.toString()))
                }
                // Deep link to add extension store
                else if (intent.isAddExtensionStoreIntent()) {
                    intent.data?.getQueryParameter("url")?.let { repoUrl ->
                        navigator.replaceAll(ExtensionStoresRoute)
                        resultEventBus.sendResult(ExtensionStoreDeepLinkEvent(repoUrl))
                    }
                }
                null
            }
            else -> return false
        }

        if (tabToOpen != null) {
            resultEventBus.sendResult<TabEvent>(tabToOpen)
        }

        ready = true
        return true
    }

    private fun Intent.isAddExtensionStoreIntent(): Boolean {
        return (scheme == "tachiyomi" && data?.host == "add-repo") ||
            (scheme == "mihon" && data?.host == "extension-store")
    }

    companion object {
        const val INTENT_SEARCH = "eu.kanade.tachiyomi.SEARCH"
        const val INTENT_SEARCH_QUERY = "query"
        const val INTENT_SEARCH_FILTER = "filter"

        // KUN -->
        /**
         * The model-selection migration was decided in this process; see [MigrateOcrModels]. Static on
         * purpose: an activity recreation (rotation) must not run the check — and its failure notice —
         * again.
         */
        private val modelMigrationChecked = AtomicBoolean(false)
        // KUN <--
    }
}

// Splash screen
private val SPLASH_MIN_DURATION = 500.milliseconds
private val SPLASH_MAX_DURATION = 5.seconds
private const val SPLASH_EXIT_ANIM_DURATION = 400L // ms

// KUN -->
/**
 * How long the upgrade migration watches its download before giving up on reporting a failure. Long
 * enough for an immediate "no network" failure to surface, short enough that a real download (which
 * reports its progress in Settings) does not keep a coroutine suspended for the activity's lifetime.
 */
private const val MIGRATION_NOTICE_TIMEOUT_MS = 30_000L
// KUN <--

private val MIGRATING_SCREEN_MIN_DURATION = 1.seconds
private val APP_UPDATE_CHECK_INTERVAL = 6.hours
