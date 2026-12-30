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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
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
import androidx.core.view.OneShotPreDrawListener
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
import eu.kanade.core.preference.asState
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.resume.InstantResumePreferences
import eu.kanade.domain.source.interactor.GetIncognitoState
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.presentation.components.AppStateBanners
import eu.kanade.presentation.components.DownloadedOnlyBannerBackgroundColor
import eu.kanade.presentation.components.IncognitoModeBannerBackgroundColor
import eu.kanade.presentation.components.IndexingBannerBackgroundColor
import eu.kanade.presentation.more.AppMigratingScreen
import eu.kanade.presentation.more.settings.screen.ConfigureExhDialog
import eu.kanade.presentation.more.settings.screen.about.WhatsNewDialog
import eu.kanade.presentation.more.settings.screen.browse.ExtensionStoreDeepLinkEvent
import eu.kanade.presentation.more.settings.screen.openSettings
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.extension.ExtensionAutoUpdateWorker
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.ui.base.activity.BaseActivity
import eu.kanade.tachiyomi.ui.base.delegate.SecureActivityDelegate
import eu.kanade.tachiyomi.ui.base.delegate.shouldDeferIntentUntilUnlock
import eu.kanade.tachiyomi.ui.home.TabEvent
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.util.system.dpToPx
import eu.kanade.tachiyomi.util.system.isBenchmarkBuildType
import eu.kanade.tachiyomi.util.system.isMeteredNetwork
import eu.kanade.tachiyomi.util.system.isNavigationBarNeedsScrim
import eu.kanade.tachiyomi.util.system.isPreviewBuildType
import eu.kanade.tachiyomi.util.view.setComposeContent
import exh.debug.DebugToggles
import exh.debug.asPref
import exh.eh.EHentaiUpdateWorker
import exh.log.DebugModeOverlay
import exh.source.BlacklistedSources
import exh.source.EH_SOURCE_ID
import exh.source.EXH_SOURCE_ID
import exh.source.ExhPreferences
import exh.source.MERGED_SOURCE_ID
import exh.syDebugVersion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.app.di.AppGraph
import mihon.app.di.appGraph
import mihon.core.metro.metroGraph
import mihon.core.migration.Migrator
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
import mihon.core.navigation.TrackInfoDialogRoute
import mihon.core.navigation.appEntries
import mihon.core.navigation.predictiveBackPop
import mihon.core.navigation.rememberNavigator
import mihon.core.navigation.rememberOverlaySheetSceneStrategy
import mihon.core.navigation.rememberPredictiveBackNavEntryDecorator
import mihon.core.navigation.rememberTwoPaneSettingsSceneStrategy
import mihon.data.cache.ChapterCache
import mihon.domain.database.repository.DatabaseRepository
import mihon.presentation.core.util.isTabletUi
import soup.compose.material.motion.animation.materialSharedAxisX
import soup.compose.material.motion.animation.rememberSlideDistance
import tachiyomi.core.common.Constants
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.release.interactor.GetApplicationRelease
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import tachiyomi.presentation.widget.WidgetManager
import java.util.LinkedList
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

class MainActivity : BaseActivity() {

    // P19-203: intent received while the app lock is pending.
    private var pendingLockedIntent: android.content.Intent? = null
    private var pendingLockedNavigator: Navigator? = null
    private var pendingLockedResultEventBus: ResultEventBus? = null

    private val graph: AppGraph by lazy { metroGraph() }

    // SY -->
    @Inject private lateinit var exhPreferences: ExhPreferences
    // SY <--

    @Inject private lateinit var libraryPreferences: LibraryPreferences

    @Inject private lateinit var preferences: BasePreferences

    @Inject private lateinit var widgetManager: WidgetManager

    // Item 3/S3: injected as Lazy — resolving DownloadCache chains into SourceManager and then
    // ExtensionManager, all of which used to be constructed synchronously in graph.inject before
    // super.onCreate and competed with the first paint. First access happens off the main thread
    // (warm-up below) or joins it, so the user-visible behavior is unchanged.
    @Inject private lateinit var downloadCache: Lazy<DownloadCache>

    // Item 3/S3: only used after onCreate (auto-clear on launch, reader loading) — resolved on
    // first access instead of at inject time.
    @Inject private lateinit var chapterCache: Lazy<ChapterCache>

    @Inject private lateinit var databaseRepository: DatabaseRepository

    private val isAppMigrating = MutableStateFlow(Migrator.isRunning)

    // SY -->
    // SY <--

    @Inject private lateinit var getIncognitoState: GetIncognitoState

    // Item 3/S3: injected as Lazy. Construction happens in the warm-up below on
    // Dispatchers.Default (or joins it on first access), not synchronously at inject time.
    @Inject private lateinit var extensionManager: Lazy<ExtensionManager>

    // SY -->
    @Inject private lateinit var sourcePreferences: SourcePreferences

    @Inject private lateinit var preferenceStore: PreferenceStore
    // SY <--

    // SY -->
    // Item 5: Instant Resume. The decision data only: the ID-only snapshot prefs, the
    // reader-side switch, and two cheap DB interactors used to validate the snapshot.
    // None of these chain into extension loading, so inject() stays as light as item 3
    // left it.
    @Inject private lateinit var instantResumePreferences: InstantResumePreferences

    @Inject private lateinit var readerPreferences: ReaderPreferences

    @Inject private lateinit var getManga: GetManga

    @Inject private lateinit var getChapter: GetChapter
    // SY <--

    // To be checked by splash screen. If true then splash screen will be removed.
    var ready = false

    // Splash bound counts from activity creation, not from after setComposeContent (P21-COLD-06).
    private val launchStartMillis = System.currentTimeMillis()

    private var navigator: Navigator? = null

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

    // Item 3/S4: `firstPaint` was never flipped anywhere, so queued idle-until-urgent work
    // silently never ran (the EH background scheduler and the EXH upload-settings warning both
    // relied on it). Drain the queue once the first frame is about to be drawn.
    private fun drainIuuQueue() {
        firstPaint = true
        while (iuuQueue.isNotEmpty()) {
            try {
                iuuQueue.removeFirst().invoke()
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Idle-until-urgent task failed" }
            }
        }
    }
    // SY <--

    override fun onResume() {
        super.onResume()
        val pending = pendingLockedIntent
        val pendingNavigator = pendingLockedNavigator
        val pendingBus = pendingLockedResultEventBus
        if (pending != null && pendingNavigator != null && pendingBus != null &&
            !SecureActivityDelegate.isUnlockPending(this)
        ) {
            pendingLockedIntent = null
            pendingLockedNavigator = null
            pendingLockedResultEventBus = null
            handleIntentAction(pending, pendingNavigator, pendingBus)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Duplicate launcher activity: finish before inject/warm-up pay for construction (P21-COLD-07).
        if (!isTaskRoot) {
            super.onCreate(savedInstanceState)
            finish()
            return
        }
        graph.inject(this)
        widgetManager.init(lifecycleScope)
        val isLaunch = savedInstanceState == null

        // SY -->
        // Item 3/S3: the three heavy singletons above are Lazy now. Resolve them off the main
        // thread so their construction never competes with the first paint; any first UI access
        // simply joins the running or finished resolution (Metro double-checks singletons).
        lifecycleScope.launch(Dispatchers.Default) {
            // Library caches only warm for a plain library start (P21-COLD-03).
            if (initialRoute() is HomeRoute) {
                downloadCache.value
                chapterCache.value
            }
            extensionManager.value
        }
        // SY <--

        // Prevent splash screen showing up on configuration changes
        val splashScreen = if (isLaunch) installSplashScreen() else null

        super.onCreate(savedInstanceState)

        if (isLaunch) {
            addAnalytics()
        }
        lifecycleScope.launch {
            // SY -->
            val migrated = Migrator.awaitAndRelease()
            // P22-ONB-03: persist the pending What's New instead of an in-memory
            // one-shot gated on isLaunch, so rotation/process death before the
            // dialog is dismissed cannot lose the announcement forever.
            if (migrated) {
                preferences.whatsNewPendingVersion.set(BuildConfig.VERSION_CODE)
            }
            // SY <--
            isAppMigrating.value = false
        }
        // Uncaught on purpose: a failed database migration otherwise leaves the migrating screen up for good,
        // while the crash screen tells what went wrong and lets the logs be shared
        lifecycleScope.launch { databaseRepository.awaitOpen() }

        // Do not let the launcher create a new activity http://stackoverflow.com/questions/16283079
        if (!isTaskRoot) {
            // P19-304: a VIEW deeplink (backup file / add-repo) arriving on
            // top of e.g. the reader used to be silently finished here.
            // Forward it to the existing MainActivity with CLEAR_TOP; if
            // there is none in the task, the relaunched instance carries a
            // marker and handles the intent itself instead of looping.
            val isDeeplink = intent.action != Intent.ACTION_MAIN &&
                (intent.data != null || intent.getIntExtra("notificationId", -1) > -1)
            if (isDeeplink && !intent.getBooleanExtra(EXTRA_RELAUNCHED_NON_ROOT, false)) {
                startActivity(
                    Intent(intent)
                        .setClass(this, MainActivity::class.java)
                        .addFlags(
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                Intent.FLAG_ACTIVITY_SINGLE_TOP,
                        )
                        .putExtra(EXTRA_RELAUNCHED_NON_ROOT, true),
                )
                finish()
                return
            }
            if (!isDeeplink) {
                finish()
                return
            }
            // Relaunched deeplink with no MainActivity below: fall through
            // and handle it in this instance.
        }

        // SY -->
        @Suppress("KotlinConstantConditions", "SimplifyBooleanWithConstants")
        val hasDebugOverlay = (BuildConfig.DEBUG || BuildConfig.BUILD_TYPE == "releaseTest") && !isBenchmarkBuildType

        // SY <--

        setComposeContent {
            val appMigrating by isAppMigrating.collectAsState()
            val databaseMigrating by databaseRepository.isMigrating.collectAsState()
            val databaseOpen by databaseRepository.isOpen.collectAsState()
            val migrating = appMigrating || databaseMigrating
            if (!databaseOpen && !migrating) {
                // Migration state not known yet: hold on splash instead of composing
                // Library and then swapping to the migrating screen (P21-COLD-04).
                return@setComposeContent
            }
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
            // SY -->
            // Item 3/S3: the cache is resolved off the main thread, so the banner state starts
            // false and follows the flow as soon as the warm-up finishes. isInitializing only
            // reports true during full download-index re-scans and is debounced by one second
            // anyway, so nothing user-visible changes.
            var indexing by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                downloadCache.value.isInitializing.collect { indexing = it }
            }
            // SY <--

            val isSystemInDarkTheme = isSystemInDarkTheme()
            val statusBarBackgroundColor = when {
                indexing -> IndexingBannerBackgroundColor
                downloadOnly -> DownloadedOnlyBannerBackgroundColor
                incognito -> IncognitoModeBannerBackgroundColor
                else -> MaterialTheme.colorScheme.surface
            }
            LaunchedEffect(isSystemInDarkTheme, statusBarBackgroundColor) {
                // Draw edge-to-edge and set system bars color to transparent
                val lightStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.BLACK)
                val darkStyle = SystemBarStyle.dark(Color.TRANSPARENT)
                enableEdgeToEdge(
                    statusBarStyle = if (statusBarBackgroundColor.luminance() > 0.179f) lightStyle else darkStyle,
                    navigationBarStyle = if (isSystemInDarkTheme) darkStyle else lightStyle,
                )
            }

            val navigator = rememberNavigator(initialRoute())
            val twoPaneStrategy = rememberTwoPaneSettingsSceneStrategy<NavKey>()
            val overlaySheetSceneStrategy = rememberOverlaySheetSceneStrategy<NavKey>()
            val resultEventBus = rememberResultEventBus()
            val resultEventBusNavEntryDecorator = rememberResultEventBusNavEntryDecorator<NavKey>(
                resultEventBus = resultEventBus,
            )

            CompositionLocalProvider(
                LocalNavigator provides navigator,
                LocalAssistContentManager provides assistContentManager,
            ) {
                LaunchedEffect(navigator) {
                    this@MainActivity.navigator = navigator

                    if (isLaunch) {
                        // Set start screen
                        val handledByIntent = handleIntentAction(intent, navigator, resultEventBus)

                        // SY -->
                        // Item 5: only when the intent itself claims nothing (plain launcher
                        // open — no deep link, shortcut, notification or search intent; those
                        // already ran above and won) does the Instant Resume snapshot get its
                        // turn at claiming the start position.
                        if (!handledByIntent) {
                            maybeInstantResume()
                        }
                        // SY <--

                        // Reset Incognito Mode on relaunch
                        preferences.incognitoMode.set(false)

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

                // SY -->
                LaunchedEffect(navigator, resultEventBus) {
                    SecureActivityDelegate.requireUnlockFlow.collect { locked ->
                        if (!locked) {
                            pendingLockedIntent?.let { pending ->
                                pendingLockedIntent = null
                                handleIntentAction(pending, navigator, resultEventBus)
                            }
                        }
                    }
                }
                // SY <--

                val currentRoute = navigator.current
                LaunchedEffect(currentRoute) {
                    (currentRoute as? BrowseSourceRoute)?.sourceId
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
                            modifier = Modifier.windowInsetsPadding(scaffoldInsets),
                        )
                    },
                    contentWindowInsets = scaffoldInsets,
                ) { contentPadding ->
                    // Consume insets already used by app state banners
                    Box {
                        val slideDistance = rememberSlideDistance()
                        val animationsOff = androidx.compose.ui.platform.LocalContext.current
                            .appGraph.uiPreferences.lightAnimationsOff.get()
                        NavigatorDisplay(
                            navigator = navigator,
                            sceneStrategies = listOf(twoPaneStrategy, overlaySheetSceneStrategy),
                            transitionSpec = {
                                if (animationsOff) {
                                    androidx.compose.animation.ContentTransform(
                                        androidx.compose.animation.EnterTransition.None,
                                        androidx.compose.animation.ExitTransition.None,
                                    )
                                } else {
                                    materialSharedAxisX(forward = true, slideDistance = slideDistance)
                                }
                            },
                            popTransitionSpec = {
                                if (animationsOff) {
                                    androidx.compose.animation.ContentTransform(
                                        androidx.compose.animation.EnterTransition.None,
                                        androidx.compose.animation.ExitTransition.None,
                                    )
                                } else {
                                    materialSharedAxisX(forward = false, slideDistance = slideDistance)
                                }
                            },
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
                }

                HandleOnNewIntent(
                    context = context,
                    navigator = navigator,
                    resultEventBus = resultEventBus,
                )

                if (!isBenchmarkBuildType) {
                    if (isLaunch) CheckForUpdates()
                    ShowOnboarding()
                }
            }

            // SY -->
            if (hasDebugOverlay) {
                val isDebugOverlayEnabled by remember {
                    DebugToggles.ENABLE_DEBUG_OVERLAY.asPref(preferenceStore, lifecycleScope)
                }
                val enableSourceBlacklist by remember {
                    sourcePreferences.enableSourceBlacklist.asState(lifecycleScope)
                }
                if (isDebugOverlayEnabled) {
                    DebugModeOverlay(enableSourceBlacklist)
                }
            }
            // SY <--

            var showChangelog by rememberSaveable { mutableStateOf(false) }
            // SY -->
            val whatsNewPending by preferences.whatsNewPendingVersion.collectAsState()
            // Pending version alone gates the dialog: dismissing clears it to
            // 0, and this effect must not re-show from a stale migration flag.
            LaunchedEffect(whatsNewPending) {
                if (whatsNewPending != 0 && preferences.shownOnboardingFlow.get() &&
                    !BuildConfig.DEBUG && !isBenchmarkBuildType
                ) {
                    showChangelog = true
                }
            }
            // SY <--
            if (showChangelog) {
                // SY -->
                WhatsNewDialog(
                    onDismissRequest = {
                        showChangelog = false
                        preferences.whatsNewPendingVersion.set(0)
                    },
                )
                // SY <--
            }

            // P19-503: migration failure must be visible in-app, not only
            // via a notification the user may have declined.
            val migrationFailed by Migrator.migrationFailed.collectAsState()
            var migrationFailedDismissed by remember { mutableStateOf(false) }
            if (migrationFailed && !migrationFailedDismissed) {
                AlertDialog(
                    onDismissRequest = { migrationFailedDismissed = true },
                    title = { Text(text = stringResource(MR.strings.migration_failed_title)) },
                    text = { Text(text = stringResource(MR.strings.migration_failed_body)) },
                    confirmButton = {
                        TextButton(onClick = { migrationFailedDismissed = true }) {
                            Text(text = stringResource(MR.strings.action_ok))
                        }
                    },
                )
            }

            // SY -->
            ConfigureExhDialog(run = runExhConfigureDialog, onRunning = { runExhConfigureDialog = false })
            // SY <--
        }

        splashScreen?.setKeepOnScreenCondition {
            val elapsed = System.currentTimeMillis() - launchStartMillis
            elapsed <= SPLASH_MIN_DURATION || (!ready && elapsed <= SPLASH_MAX_DURATION)
        }
        setSplashScreenExitAnimation(splashScreen)

        // SY -->
        // Item 3/S4: run the queued idle-until-urgent work right before the first frame is drawn
        // (after composition effects, so tasks queued during composition are included).
        OneShotPreDrawListener.add(findViewById<View>(android.R.id.content)) { drainIuuQueue() }
        // SY <--

        if (isLaunch && libraryPreferences.autoClearChapterCache.get()) {
            lifecycleScope.launch { chapterCache.value.clear() }
        }

        // SY -->
        if (!exhPreferences.isHentaiEnabled.get()) {
            BlacklistedSources.HIDDEN_SOURCES += EH_SOURCE_ID
            BlacklistedSources.HIDDEN_SOURCES += EXH_SOURCE_ID
        }
        // SY <--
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

    @Composable
    private fun CheckForUpdates() {
        val context = LocalContext.current
        val navigator = LocalNavigator.current

        // SY -->
        // TachiRust app updates from our own GitHub release. Silent on any
        // failure; the checker throttles itself for the GitHub rate limit.
        LaunchedEffect(Unit) {
            if (!preferences.autoCheckAppUpdate.get()) return@LaunchedEffect
            // Background checks never spend mobile data unless the user
            // turned the unmetered-only gate off; a manual check in
            // Settings > About always works.
            if (preferences.updatesUnmeteredOnly.get() && context.isMeteredNetwork()) {
                return@LaunchedEffect
            }
            try {
                val update = context.appGraph.tachirisUpdateChecker.check()
                if (
                    update != null &&
                    update.version != preferences.skippedAppUpdate.get() &&
                    navigator.routes.none { it is NewUpdateRoute } &&
                    navigator.routes.lastOrNull() is HomeRoute
                ) {
                    navigator.push(
                        NewUpdateRoute(
                            versionName = update.version,
                            changelogInfo = update.info,
                            releaseLink = update.releaseLink,
                            downloadLink = update.downloadLink,
                            downloadDigest = update.downloadDigest,
                            downloadSize = update.downloadSize,
                        ),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.INFO, e) { "TachiRust update check failed" }
            }
        }
        // SY <--

        // Extensions updates
        LaunchedEffect(Unit) {
            try {
                // Respect the same unmetered gate as other update checks.
                if (!preferences.autoCheckAppUpdate.get() ||
                    (preferences.updatesUnmeteredOnly.get() && isMeteredNetwork())
                ) {
                    // still schedule the periodic worker below
                } else {
                    extensionManager.value.checkForUpdates()
                }
                // SY -->
                ExtensionAutoUpdateWorker.setupTask(this@MainActivity)
                // SY <--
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

    /** Route the first composition should build, from the launch intent (P21-COLD-03). */
    private fun initialRoute(): androidx.navigation3.runtime.NavKey {
        if (!preferences.shownOnboardingFlow.get()) return OnboardingRoute
        return when (intent.action) {
            Constants.SHORTCUT_UPDATES -> HomeRoute("updates")
            Constants.SHORTCUT_HISTORY -> HomeRoute("history")
            Constants.SHORTCUT_SOURCES, Constants.SHORTCUT_EXTENSIONS -> HomeRoute("browse")
            Constants.SHORTCUT_DOWNLOADS -> HomeRoute("more")
            Intent.ACTION_SEARCH, Intent.ACTION_SEND, "com.google.android.gms.actions.SEARCH_ACTION" -> {
                val query = intent.getStringExtra(SearchManager.QUERY) ?: intent.getStringExtra(Intent.EXTRA_TEXT)
                if (!query.isNullOrEmpty()) DeepLinkRoute(query) else HomeRoute()
            }
            INTENT_SEARCH -> {
                val query = intent.getStringExtra(INTENT_SEARCH_QUERY)
                if (!query.isNullOrEmpty()) {
                    GlobalSearchRoute(query, intent.getStringExtra(INTENT_SEARCH_FILTER))
                } else {
                    HomeRoute()
                }
            }
            Intent.ACTION_VIEW -> when {
                intent.data.toString().endsWith(".tachibk") -> RestoreBackupRoute(intent.data.toString())
                intent.isAddExtensionStoreIntent() -> ExtensionStoresRoute
                else -> HomeRoute()
            }
            else -> HomeRoute()
        }
    }

    private fun handleIntentAction(
        intent: Intent,
        navigator: Navigator,
        resultEventBus: ResultEventBus,
    ): Boolean {
        // P19-203: while locked, queue actionable intents instead of
        // dismissing notifications / navigating behind the lock screen.
        if (SecureActivityDelegate.isUnlockPending(this) && intent.isActionableIntent()) {
            pendingLockedIntent = Intent(intent)
            pendingLockedNavigator = navigator
            pendingLockedResultEventBus = resultEventBus
            return true
        }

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
            Intent.ACTION_APPLICATION_PREFERENCES -> {
                navigator.popToRoot()
                navigator.openSettings(twoPane = resources.configuration.isTabletUi())
                null
            }
            Intent.ACTION_SEARCH, Intent.ACTION_SEND, "com.google.android.gms.actions.SEARCH_ACTION" -> {
                // If the intent match the "standard" Android search intent
                // or the Google-specific search intent (triggered by saying or typing "search *query* on *Tachiyomi*" in Google Search/Google Assistant)

                // Get the search query provided in extras, and if not null, perform a global search with it.
                val query = (intent.getStringExtra(SearchManager.QUERY) ?: intent.getStringExtra(Intent.EXTRA_TEXT))
                    ?.trim()?.take(500)
                if (!query.isNullOrEmpty()) {
                    navigator.push(DeepLinkRoute(query))
                }
                null
            }
            INTENT_SEARCH -> {
                val query = intent.getStringExtra(INTENT_SEARCH_QUERY)?.trim()?.take(500)
                if (!query.isNullOrEmpty()) {
                    val filter = intent.getStringExtra(INTENT_SEARCH_FILTER)
                    navigator.push(GlobalSearchRoute(query, filter))
                }
                null
            }
            Intent.ACTION_VIEW -> {
                // Handling opening of backup files
                val data = intent.data
                val path = data?.path.orEmpty()
                if (data != null && (path.endsWith(".tachibk") || path.endsWith(".tachibk.enc"))) {
                    // Keep the read grant alive across process death where possible.
                    if (data.scheme == "content") {
                        runCatching {
                            contentResolver.takePersistableUriPermission(
                                data,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION,
                            )
                        }
                    }
                    navigator.push(RestoreBackupRoute(data.toString()))
                }
                // Deep link to add extension store
                else if (intent.isAddExtensionStoreIntent()) {
                    intent.data?.getQueryParameter("url")?.let { repoUrl ->
                        navigator.push(ExtensionStoresRoute)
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

    private fun Intent.isActionableIntent(): Boolean {
        if (getIntExtra("notificationId", -1) > -1) return true
        return action in setOf(
            Constants.SHORTCUT_LIBRARY,
            Constants.SHORTCUT_MANGA,
            Constants.SHORTCUT_UPDATES,
            Constants.SHORTCUT_HISTORY,
            Constants.SHORTCUT_SOURCES,
            Constants.SHORTCUT_EXTENSIONS,
            Constants.SHORTCUT_DOWNLOADS,
            Intent.ACTION_APPLICATION_PREFERENCES,
            Intent.ACTION_SEARCH,
            Intent.ACTION_SEND,
            Intent.ACTION_VIEW,
            "com.google.android.gms.actions.SEARCH_ACTION",
            INTENT_SEARCH,
        )
    }

    private fun Intent.isAddExtensionStoreIntent(): Boolean {
        return (scheme == "tachiyomi" && data?.host == "add-repo") ||
            (scheme == "mihon" && data?.host == "extension-store")
    }

    // SY -->

    /**
     * Item 5: Instant Resume. Runs once per process, on a plain cold start, after the
     * app and database migrations finished (this point in composition is only reached
     * once the migrating screens are gone) and after [handleIntentAction] decided the
     * intent claimed nothing. If every check passes, the reader is launched on top of
     * the still-initialising MainActivity — the default tab keeps loading behind it.
     *
     * Every failure mode below returns quietly and the app behaves exactly like before
     * (default tab); a snapshot that can never resolve again is cleared, one that might
     * become valid again is kept, and nothing in here can blank the screen or crash the
     * app — any unexpected exception is caught, the snapshot dropped, and the normal
     * UI is already on screen behind us.
     */
    private suspend fun maybeInstantResume() {
        // One shot per process: recreations and back-outs must not auto-resume again.
        if (didInstantResume || isBenchmarkBuildType) return
        didInstantResume = true
        val startedAt = System.currentTimeMillis()
        val startRoutes = navigator?.routes?.toList()
        try {
            // The switch (Reader settings; also restored like any user setting).
            if (!readerPreferences.instantResume.get()) return
            // Fresh installs / anything before onboarding has no snapshot anyway; keep
            // the check so onboarding can never be jumped by a stale snapshot.
            if (!preferences.shownOnboardingFlow.get()) return
            val snapshot = instantResumePreferences.read() ?: return

            withContext(Dispatchers.IO) {
                // Manga gone (deleted, or taken by the item 4 non-library sweep): the
                // snapshot can never resolve again — drop it.
                val manga = getManga.await(snapshot.mangaId)
                if (manga == null) {
                    instantResumePreferences.clear()
                    return@withContext
                }
                // Chapter gone: same reasoning — deleted chapters never come back with
                // the same id. For merged manga the chapter may belong to a child entry
                // (different mangaId by design), so membership is not required there;
                // the reader itself validates it against the merged chapter list.
                val chapter = getChapter.await(snapshot.chapterId)
                if (chapter == null ||
                    (chapter.mangaId != snapshot.mangaId && manga.source != MERGED_SOURCE_ID)
                ) {
                    instantResumePreferences.clear()
                    return@withContext
                }

                withContext(Dispatchers.Main) {
                    if (isFinishing || isDestroyed) return@withContext
                    // The user already went somewhere, or validation took so
                    // long that resuming now would hijack the screen.
                    if (System.currentTimeMillis() - startedAt > INSTANT_RESUME_MAX_DELAY_MS) return@withContext
                    val routesNow = navigator?.routes?.toList()
                    if (startRoutes != null && routesNow != null && routesNow != startRoutes) {
                        return@withContext
                    }
                    logcat(LogPriority.INFO) {
                        "Instant resume: manga ${snapshot.mangaId} chapter ${snapshot.chapterId} page ${snapshot.page}"
                    }
                    // The reader loads its own data, restores the page (snapshot page if
                    // known, otherwise the chapter's last read page from the DB), and its
                    // existing hasValidArgs/initError paths cover anything unexpected.
                    startActivity(ReaderActivity.newIntent(this@MainActivity, snapshot.mangaId, snapshot.chapterId, snapshot.page))
                }
            }
        } catch (e: Exception) {
            // Corrupt snapshot or anything unexpected: old behaviour, always.
            logcat(LogPriority.ERROR, e) { "Instant resume failed; falling back to the default tab" }
            instantResumePreferences.clear()
        }
    }
    // SY <--

    // SY -->
    // Preview-build analytics removed with the Firebase teardown.
    private fun addAnalytics() {
    }
    // SY <--

    companion object {
        private const val INSTANT_RESUME_MAX_DELAY_MS = 3_000L
        const val INTENT_SEARCH = "eu.kanade.tachiyomi.SEARCH"
        private const val EXTRA_RELAUNCHED_NON_ROOT = "relaunched_non_root"
        const val INTENT_SEARCH_QUERY = "query"
        const val INTENT_SEARCH_FILTER = "filter"

        // SY -->
        // Item 5: Instant Resume is once per process lifetime. A cold start can only
        // happen once per process; guarding with this flag also keeps a recreated
        // activity (config change, back-out-and-return within the same process) from
        // auto-resuming again — the user already left the reader once.
        @Volatile
        private var didInstantResume = false
        // SY <--
    }
}

// Splash screen
private const val SPLASH_MIN_DURATION = /* SY --> */ 0 /* SY <-- */ // ms
private const val SPLASH_MAX_DURATION = 5000 // ms
private const val SPLASH_EXIT_ANIM_DURATION = 400L // ms

private val MIGRATING_SCREEN_MIN_DURATION = 1.seconds
private val APP_UPDATE_CHECK_INTERVAL = 6.hours
