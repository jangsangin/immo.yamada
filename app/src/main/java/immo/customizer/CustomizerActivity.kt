package immo.customizer

import android.app.LocaleConfig
import android.app.LocaleManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.lifecycleScope
import immo.controlcentre.PanelSettings
import immo.yamada.LockeryApplication
import immo.yamada.R
import immo.yamada.WidgetActivity
import immo.yamada.WidgetSettings
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.Slider
import io.github.suqi8.coui.kmp.basic.DropdownImpl
import io.github.suqi8.coui.kmp.basic.DropdownItem
import io.github.suqi8.coui.kmp.basic.ListPopupColumn
import io.github.suqi8.coui.kmp.basic.PopupPositionProvider
import io.github.suqi8.coui.kmp.basic.preciseClickAnchor
import io.github.suqi8.coui.kmp.basic.rememberPreciseClickState
import io.github.suqi8.coui.kmp.overlay.OverlayListPopup
import io.github.suqi8.coui.kmp.window.WindowListPopup
import io.github.suqi8.coui.kmp.basic.TopAppBarSearchBar
import io.github.suqi8.coui.kmp.basic.rememberTopAppBarSearchState
import io.github.suqi8.coui.kmp.basic.topAppBarSearchContent
import io.github.suqi8.coui.kmp.basic.topAppBarSearchResults
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.overlay.OverlayDialog
import io.github.suqi8.coui.kmp.blur.MaterialBlurDefaults
import io.github.suqi8.coui.kmp.blur.couiMaterialBlur
import io.github.suqi8.coui.kmp.blur.isRuntimeShaderSupported
import io.github.suqi8.coui.kmp.layout.DialogDefaults
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private val settingsWrites = Dispatchers.IO.limitedParallelism(1)

open class CustomizerActivity : WidgetActivity() {
    override val standaloneWidgetEditor = false
    private enum class Page { HOME, GRID, GRID_APPEARANCE, WIDGETS, SETTINGS, DIAGNOSTICS, CONTRIBUTORS }
    private enum class Export(val title: Int, val incomplete: Int, val failed: Int) {
        REPORT(R.string.report_export, R.string.report_logs_unavailable, R.string.report_failed),
        APKS(R.string.apks_export, R.string.apks_incomplete, R.string.apks_failed),
    }
    private enum class Restart(val title: Int, val description: Int, val command: String?) {
        LAUNCHER(R.string.restart_launcher, R.string.restart_launcher_help, null),
        SYSTEM_UI(
            R.string.restart_system_ui,
            R.string.restart_system_ui_help,
            "pid=\$(/system/bin/pidof -s ${WidgetSettings.SYSTEM_UI}) && kill -TERM \"\$pid\"",
        ),
        SOFT(R.string.restart_soft, R.string.restart_soft_help, "/system/bin/setprop ctl.restart zygote"),
        WALLPAPERS(
            R.string.restart_wallpapers,
            R.string.restart_wallpapers_help,
            "/system/bin/am force-stop --user current ${WidgetSettings.EDITOR}",
        ),
    }
    private val page by lazy {
        if (this is CustomizerDetailActivity) {
            Page.entries.firstOrNull { it.name == intent.getStringExtra("page") } ?: Page.HOME
        } else Page.HOME
    }

    private var palette by mutableStateOf(SettingsPalette.SYSTEM)

    private fun updateColorScheme(value: SettingsPalette) {
        palette = value
        SettingsPalette.preferences(this).edit().putString("color_scheme", value.key).apply()
    }

    private var moduleEnabled by mutableStateOf(true)
    private var gridEnabled by mutableStateOf(false)
    private var widgetCount by mutableIntStateOf(0)
    private var exporting by mutableStateOf<Export?>(null)
    private var restarting by mutableStateOf<Restart?>(null)
    private var standaloneGrid by mutableStateOf(false)
    private val moduleConnection get() = (application as LockeryApplication).moduleConnected
    private val appInfo by lazy {
        packageManager.getPackageInfo(packageName, android.content.pm.PackageManager.PackageInfoFlags.of(0))
    }
    private val version get() = appInfo.versionName.orEmpty()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        palette = SettingsPalette.read(this)
        setContent {
            val dark = isSystemInDarkTheme()
            val colors = rememberSettingsColors(dark, palette)
            COUITheme(colors = colors.scheme) {
                CustomizerScreen(colors)
            }
        }
        if (page == Page.HOME && savedInstanceState == null) openWidgetLink(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openWidgetLink(intent)
    }

    override fun onResume() {
        super.onResume()
        palette = SettingsPalette.read(this)
        refreshModules()
    }

    private fun refreshModules() {
        if (page != Page.HOME && page != Page.GRID) return
        lifecycleScope.launch {
            if (page == Page.HOME) {
                widgetCount = withContext(Dispatchers.IO) { WidgetSettings.instances(applicationContext).count { it.active } }
            }
            standaloneGrid = withContext(Dispatchers.IO) { PanelSettings.standaloneInstalled(applicationContext) }
        }
        moduleEnabled = PanelSettings.moduleConfigured(this)
        gridEnabled = PanelSettings.configured(this)
    }

    private fun saveSetting(write: () -> Boolean, restore: () -> Unit) {
        lifecycleScope.launch {
            if (!withContext(settingsWrites + NonCancellable) { write() }) {
                restore()
                toast(R.string.customizer_save_error)
            }
        }
    }

    private fun openWidgetLink(intent: Intent?) {
        if (intent?.action == "immo.yamada.action.EDIT_WIDGETS") openWidgetEditor()
    }

    private fun openWidgetEditor() = startActivity(Intent(this, WidgetActivity::class.java))

    private fun export(kind: Export, includeLogs: Boolean = false) {
        if (exporting != null) return
        exporting = kind
        lifecycleScope.launch {
            try {
                val archive = withContext(Dispatchers.IO) {
                    when (kind) {
                        Export.REPORT -> BugReport.createDiagnostics(application as LockeryApplication, mapOf(
                            "Yamada tweaks enabled" to PanelSettings.moduleConfigured(applicationContext).toString(),
                            "Control centre grid enabled" to PanelSettings.configured(applicationContext).toString(),
                            "Lock screen widgets configured" to WidgetSettings.instances(applicationContext).count { it.active }.toString(),
                            "LSPosed preferences service connected" to moduleConnection.value.toString(),
                        ), includeLogs)
                        Export.APKS -> BugReport.createSystemApks(applicationContext)
                    }
                }
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "application/zip"
                    putExtra(Intent.EXTRA_STREAM, archive.uri)
                    clipData = ClipData.newRawUri("Yamada", archive.uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(send, getString(kind.title)))
                if (archive.incomplete) toast(kind.incomplete)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: ActivityNotFoundException) {
                toast(R.string.report_share_unavailable)
            } catch (_: Exception) {
                toast(kind.failed)
            } finally {
                exporting = null
            }
        }
    }

    private fun toast(message: Int) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private fun restart(target: Restart) {
        if (restarting != null || exporting != null) return
        val wallpapers = if (target == Restart.WALLPAPERS) {
            Intent(Intent.ACTION_SET_WALLPAPER).setPackage(WidgetSettings.EDITOR)
        } else null
        if (wallpapers != null && wallpapers.resolveActivity(packageManager) == null) {
            toast(R.string.restart_wallpapers_unavailable)
            return
        }
        val command = target.command ?: launcherRestartCommand()
        if (command == null) {
            toast(R.string.restart_launcher_unavailable)
            return
        }
        restarting = target
        lifecycleScope.launch {
            try {
                if (!withContext(Dispatchers.IO) { runRootCommand(command, 60) }) {
                    toast(R.string.restart_failed)
                } else if (wallpapers != null) {
                    startActivity(wallpapers)
                } else if (target == Restart.SYSTEM_UI) {
                    toast(R.string.restart_system_ui_started)
                }
            } catch (_: ActivityNotFoundException) {
                toast(R.string.restart_wallpapers_unavailable)
            } catch (_: SecurityException) {
                toast(R.string.restart_wallpapers_unavailable)
            } finally {
                restarting = null
            }
        }
    }

    private fun launcherRestartCommand(): String? {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val launcher = packageManager.resolveActivity(home, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName ?: return null
        if (launcher == "android" || launcher == packageName || !launcher.matches(Regex("[A-Za-z0-9_.]+"))) return null
        return "/system/bin/am force-stop --user current $launcher"
    }

    private fun updateModuleEnabled(checked: Boolean) {
        moduleEnabled = checked
        saveSetting({ PanelSettings.setModuleConfigured(applicationContext, checked) }) {
            if (moduleEnabled == checked) moduleEnabled = PanelSettings.moduleConfigured(applicationContext)
        }
    }

    private fun updateGridEnabled(checked: Boolean) {
        gridEnabled = checked
        saveSetting({ PanelSettings.setConfigured(applicationContext, checked) }) {
            if (gridEnabled == checked) gridEnabled = PanelSettings.configured(applicationContext)
        }
    }

    private fun openDashboardLink(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            toast(R.string.dashboard_link_error)
        }
    }

    @Composable
    private fun CustomizerScreen(colors: SettingsColors) {
        var pages by rememberSaveable { mutableStateOf(arrayListOf(page)) }
        val stateHolder = rememberSaveableStateHolder()
        val scope = rememberCoroutineScope()
        val focusManager = LocalFocusManager.current
        val anchors = remember { mutableMapOf<Pair<Page, Page>, ModuleCardAnchor>() }
        var host by remember { mutableStateOf<LayoutCoordinates?>(null) }
        var transition by remember { mutableStateOf<ModulePageMotion?>(null) }
        val current = pages.last()

        var motionJob by remember { mutableStateOf<Job?>(null) }
        var backInProgress by remember { mutableStateOf(false) }
        var closing by remember { mutableStateOf(false) }
        val closingLayer = rememberGraphicsLayer()

        fun settle(motion: ModulePageMotion, open: Boolean, destination: Page) {
            motionJob?.cancel()
            closing = !open
            motionJob = scope.launch {
                motion.settle(open)
                if (transition === motion) {
                    if (!open) {
                        pages = ArrayList(pages.dropLast(1))
                        stateHolder.removeState(destination.name)
                    }
                    transition = null
                    closing = false
                }
            }
        }

        fun backMotion(): ModulePageMotion? {
            val previous = pages.getOrNull(pages.lastIndex - 1) ?: return null
            return transition ?: ModulePageMotion(anchors[previous to pages.last()]?.frameIn(host), opening = false)
                .also { transition = it }
        }

        fun back() {
            if (backInProgress || closing) return
            val motion = backMotion()
            if (motion == null) finish() else settle(motion, open = false, pages.last())
        }

        BackHandler(enabled = closing) { }
        PredictiveBackHandler(enabled = pages.size > 1 && !closing) { events ->
            val motion = backMotion() ?: return@PredictiveBackHandler
            val destination = pages.last()
            backInProgress = true
            motionJob?.cancel()
            val startingProgress = motion.progress
            try {
                events.collect { event -> motion.seek(startingProgress * (1f - event.progress)) }
                settle(motion, open = false, destination)
            } catch (_: CancellationException) {
                settle(motion, open = true, destination)
            } finally {
                backInProgress = false
            }
        }
        Box(Modifier.fillMaxSize().background(colors.canvas).clipToBounds()
            .onGloballyPositioned { host = it }
            .drawWithContent {
                drawContent()
                if (closing && current != Page.WIDGETS && transition != null && closingLayer.size.width > 0) drawLayer(closingLayer)
            }) {
            pages.forEachIndexed { index, visible ->
                key(visible) {
                    val motion = transition
                    val moving = motion?.takeIf { visible == current }
                    val underMovingPage = motion != null && index == pages.lastIndex - 1
                    val exposed = visible == current || underMovingPage
                    val closingPage = closing && moving != null
                    val interactive = (visible == current && motion == null) || (closing && underMovingPage)
                    val layer = when {
                        closingPage && visible != Page.WIDGETS -> Modifier.drawWithContent {
                            closingLayer.record { this@drawWithContent.drawContent() }
                        }.modulePageMotion(moving, colors.card, colors.canvas)
                        moving != null -> Modifier.modulePageMotion(moving, colors.card, colors.canvas)
                        exposed -> Modifier
                        else -> Modifier.drawWithContent { }
                    }
                    Box(Modifier.fillMaxSize()
                        .zIndex(if (closing && underMovingPage && current != Page.WIDGETS) 1f else 0f)
                        .then(layer).graphicsLayer().then(
                        if (interactive) Modifier.pointerInput(Unit) {
                            awaitPointerEventScope { while (true) awaitPointerEvent() }
                        } else Modifier.semantics { hideFromAccessibility() },
                    )) {
                        stateHolder.SaveableStateProvider(visible.name) {
                            PageContent(
                                colors, visible, active = interactive,
                                dockAlpha = {
                                    if (underMovingPage && motion.anchor != null) {
                                        val remaining = 1f - motion.progress
                                        remaining * remaining
                                    } else 1f
                                },
                                anchor = { next -> rememberModuleCardAnchor(anchors, visible to next) },
                                openPage = { next ->
                                    if (visible == pages.last() && next !in pages && transition == null) {
                                        val motion = ModulePageMotion(
                                            anchors[visible to next]?.frameIn(host), opening = true,
                                        )
                                        focusManager.clearFocus()
                                        pages = ArrayList(pages + next)
                                        transition = motion
                                        settle(motion, open = true, next)
                                    }
                                },
                                onBack = ::back,
                            )
                        }
                    }
                }
            }
            if (transition != null && !closing) {
                Box(Modifier.fillMaxSize().pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                    }
                })
            }
        }
    }

    @Composable
    private fun PageContent(
        colors: SettingsColors,
        page: Page,
        active: Boolean,
        dockAlpha: () -> Float,
        anchor: @Composable (Page) -> Modifier,
        openPage: (Page) -> Unit,
        onBack: () -> Unit,
    ) {
        val connected by moduleConnection.collectAsState()
        val back = stringResource(R.string.customizer_back)
        if (page == Page.HOME) {
            var searching by rememberSaveable { mutableStateOf(false) }
            var query by rememberSaveable { mutableStateOf("") }
            fun updateSearch(expanded: Boolean) {
                searching = expanded
                if (!expanded) query = ""
            }
            BackHandler(enabled = active && searching) { updateSearch(false) }
            YamadaDashboard(colors, active, searching, dockAlpha) { tab, dockSpace, toolbarTouch ->
                val search = if (tab == DashboardTab.MODULES) rememberTopAppBarSearchState(active = searching) else null
                DashboardPage(
                    title = stringResource(tab.label),
                    dockSpace = dockSpace,
                    searchState = search,
                    resizeForIme = search != null,
                    header = {
                        if (tab == DashboardTab.MODULES) TopAppBarSearchBar(
                            query = query,
                            onQueryChange = { query = it },
                            expanded = searching,
                            onExpandedChange = ::updateSearch,
                            label = stringResource(R.string.module_search),
                            cancelText = stringResource(android.R.string.cancel),
                            modifier = toolbarTouch.holdPager(),
                        )
                    },
                    actions = {
                        if (tab == DashboardTab.HOME) {
                            RestartMenu(colors, toolbarTouch.holdPager(), dockSpace)
                        }
                    },
                    contentModifier = when {
                        search == null -> Modifier
                        search.isResultsVisible -> Modifier.topAppBarSearchResults(search)
                        else -> Modifier.topAppBarSearchContent(search)
                    },
                ) {
                    when (tab) {
                        DashboardTab.HOME -> HomeContent(colors, connected)
                        DashboardTab.MODULES -> item("modules") {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                ModulesContent(colors, connected, if (searching) query else "", anchor, openPage)
                            }
                        }
                        DashboardTab.ABOUT -> AboutContent(colors, anchor, openPage)
                    }
                }
            }
            return
        }
        if (page == Page.WIDGETS) {
            WidgetEditorContent(colors, onBack)
            return
        }
        var includeLogs by rememberSaveable { mutableStateOf(true) }
        val title = stringResource(when (page) {
            Page.HOME -> R.string.customizer_home
            Page.WIDGETS -> R.string.lock_screen_widgets
            Page.GRID -> R.string.control_centre
            Page.GRID_APPEARANCE -> R.string.grid_appearance
            Page.SETTINGS -> R.string.customizer_settings
            Page.DIAGNOSTICS -> R.string.customizer_diagnostics
            Page.CONTRIBUTORS -> R.string.dashboard_contributors
        })
        SettingsPage(colors, title, back, onBack = onBack) {
            when (page) {
                Page.HOME, Page.WIDGETS -> Unit
                Page.GRID -> {
                    var cascade by rememberSaveable { mutableIntStateOf(PanelSettings.configuredCascade(this@CustomizerActivity)) }
                    var folderTileSize by rememberSaveable { mutableStateOf(PanelSettings.configuredFolderTileSize(this@CustomizerActivity)) }
                    var whiteWideTiles by rememberSaveable { mutableStateOf(PanelSettings.configuredWhiteWideTiles(this@CustomizerActivity)) }
                    var lockScreenActions by rememberSaveable { mutableStateOf(PanelSettings.configuredLockScreenActions(this@CustomizerActivity)) }
                    var pageRail by rememberSaveable { mutableStateOf(PanelSettings.configuredPageRail(this@CustomizerActivity)) }
                    var railIconsExpanded by rememberSaveable { mutableStateOf(false) }
                    var railIcons by remember { mutableStateOf(PanelSettings.configuredRailIcons(this@CustomizerActivity)) }
                    var stockPageDots by rememberSaveable { mutableStateOf(PanelSettings.configuredStockPageDots(this@CustomizerActivity)) }
                    var stockTileSize by rememberSaveable { mutableStateOf(PanelSettings.configuredStockTileSize(this@CustomizerActivity)) }
                    var shadeTheme by rememberSaveable { mutableStateOf(PanelSettings.configuredShadeTheme(this@CustomizerActivity)) }
                    SettingsGroup(colors) {
                        SettingsToggle(
                            stringResource(R.string.enable_grid), stringResource(R.string.enable_grid_help), gridEnabled,
                            onChange = ::updateGridEnabled)
                    }
                    SettingsGroup(colors) {
                        SettingsRow(colors, stringResource(R.string.grid_appearance),
                            stringResource(R.string.grid_appearance_help), icon = SettingsIcon.APPEARANCE,
                            modifier = anchor(Page.GRID_APPEARANCE), onClick = { openPage(Page.GRID_APPEARANCE) })
                        SettingsDivider(colors)
                        SettingsToggle(stringResource(R.string.grid_stock_tile_size),
                            stringResource(R.string.grid_stock_tile_size_help), stockTileSize) { checked ->
                            stockTileSize = checked
                            saveSetting({ PanelSettings.setStockTileSize(applicationContext, checked) }) {
                                if (stockTileSize == checked) stockTileSize = PanelSettings.configuredStockTileSize(applicationContext)
                            }
                        }
                        SettingsDivider(colors)
                        SettingsRow(
                            colors,
                            stringResource(R.string.grid_folder_tile_size),
                            stringResource(R.string.grid_folder_tile_size_help),
                            value = stringResource(folderTileSizeLabel(folderTileSize)),
                            onClick = {
                                // Tapping cycles through the sizes, like the rail marks.
                                val sizes = PanelSettings.FOLDER_TILE_SIZES
                                val next = sizes[(sizes.indexOf(folderTileSize) + 1) % sizes.size]
                                folderTileSize = next
                                saveSetting({ PanelSettings.setFolderTileSize(applicationContext, next) }) {
                                    if (folderTileSize == next) {
                                        folderTileSize = PanelSettings.configuredFolderTileSize(applicationContext)
                                    }
                                }
                            },
                        )
                        SettingsDivider(colors)
                        OverlayDropdownMenu(
                            colors, stringResource(R.string.grid_shade_theme), SettingsIcon.COLOR_SCHEME,
                            listOf(
                                stringResource(R.string.grid_shade_theme_system),
                                stringResource(R.string.grid_shade_theme_dark),
                                stringResource(R.string.grid_shade_theme_light),
                            ),
                            selected = shadeTheme.ordinal,
                        ) { index ->
                            val theme = PanelSettings.ShadeTheme.entries[index]
                            shadeTheme = theme
                            saveSetting({ PanelSettings.setShadeTheme(applicationContext, theme) }) {
                                if (shadeTheme == theme) shadeTheme = PanelSettings.configuredShadeTheme(applicationContext)
                            }
                        }
                        SettingsDivider(colors)
                        SettingsToggle(stringResource(R.string.grid_white_wide_tiles),
                            stringResource(R.string.grid_white_wide_tiles_help), whiteWideTiles) { checked ->
                            whiteWideTiles = checked
                            saveSetting({ PanelSettings.setWhiteWideTiles(applicationContext, checked) }) {
                                if (whiteWideTiles == checked) whiteWideTiles = PanelSettings.configuredWhiteWideTiles(applicationContext)
                            }
                        }
                        SettingsDivider(colors)
                        SettingsToggle(stringResource(R.string.grid_lock_screen_actions),
                            stringResource(R.string.grid_lock_screen_actions_help), lockScreenActions) { checked ->
                            lockScreenActions = checked
                            saveSetting({ PanelSettings.setLockScreenActions(applicationContext, checked) }) {
                                if (lockScreenActions == checked) {
                                    lockScreenActions = PanelSettings.configuredLockScreenActions(applicationContext)
                                }
                            }
                        }
                    }
                    SettingsGroup(colors) {
                        SettingsToggle(stringResource(R.string.grid_page_rail),
                            stringResource(R.string.grid_page_rail_help), pageRail) { checked ->
                            pageRail = checked
                            saveSetting({ PanelSettings.setPageRail(applicationContext, checked) }) {
                                if (pageRail == checked) pageRail = PanelSettings.configuredPageRail(applicationContext)
                            }
                        }
                        SettingsDivider(colors)
                        SettingsToggle(stringResource(R.string.grid_stock_page_dots),
                            stringResource(R.string.grid_stock_page_dots_help), stockPageDots) { checked ->
                            stockPageDots = checked
                            saveSetting({ PanelSettings.setStockPageDots(applicationContext, checked) }) {
                                if (stockPageDots == checked) stockPageDots = PanelSettings.configuredStockPageDots(applicationContext)
                            }
                        }
                        if (pageRail) {
                            SettingsDivider(colors)
                            SettingsRow(
                                colors, stringResource(R.string.grid_page_rail_icons),
                                expanded = railIconsExpanded,
                                onClick = { railIconsExpanded = !railIconsExpanded },
                            )
                            AnimatedVisibility(railIconsExpanded) {
                                Column {
                                    val marks = PanelSettings.RAIL_ICONS
                                    val choices = marks.map { mark ->
                                        DropdownItem(
                                            text = stringResource(railIconLabel(mark)),
                                            icon = { modifier ->
                                                Icon(
                                                    painterResource(railIconDrawable(mark)), null,
                                                    modifier.size(20.dp), tint = colors.accent,
                                                )
                                            },
                                        )
                                    }
                                    railIcons.forEachIndexed { page, icon ->
                                        SettingsDivider(colors)
                                        ChoiceOverlay(
                                            colors,
                                            if (page == 0) stringResource(R.string.grid_page_rail_icon_main)
                                            else stringResource(R.string.grid_page_rail_icon_panel, page),
                                            choices,
                                            selected = marks.indexOf(icon),
                                        ) { index ->
                                            val updated = railIcons.toMutableList().also { it[page] = marks[index] }
                                            railIcons = updated
                                            saveSetting({ PanelSettings.setRailIcons(applicationContext, updated) }) {
                                                if (railIcons == updated) {
                                                    railIcons = PanelSettings.configuredRailIcons(applicationContext)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    SettingsGroup(colors) {
                        SettingsRow(colors, stringResource(R.string.grid_opening_cascade),
                            stringResource(R.string.grid_opening_cascade_value, cascade))
                        Slider(
                            value = cascade.toFloat(),
                            onValueChange = { cascade = it.roundToInt() },
                            onValueChangeFinished = {
                                val requested = cascade
                                saveSetting({ PanelSettings.setCascade(applicationContext, requested) }) {
                                    if (cascade == requested) cascade = PanelSettings.configuredCascade(applicationContext)
                                }
                            },
                            valueRange = 0f..200f,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp),
                        )
                    }
                    SettingsGroup(colors, stringResource(R.string.customizer_usage)) {
                        SettingsRow(colors, stringResource(R.string.grid_edit_title), stringResource(R.string.grid_edit_help))
                        SettingsDivider(colors)
                        SettingsRow(colors, stringResource(R.string.grid_resize_title), stringResource(R.string.grid_resize_help))
                        SettingsDivider(colors)
                        SettingsRow(colors, stringResource(R.string.grid_pages_title), stringResource(R.string.grid_pages_help))
                    }
                    if (!connected) SettingsNote(colors, stringResource(R.string.lsposed_help))
                    if (standaloneGrid && !gridEnabled) SettingsNote(colors, stringResource(R.string.grid_legacy_help))
                }
                Page.GRID_APPEARANCE -> GridAppearance(colors)
                Page.SETTINGS -> {
                    SettingsGroup(colors) {
                        LanguageMenu(colors)
                        SettingsDivider(colors)
                        OverlayDropdownMenu(
                            colors, stringResource(R.string.dashboard_color_scheme), SettingsIcon.COLOR_SCHEME,
                            listOf("Yamada", stringResource(R.string.dashboard_color_system), "COUI"),
                            selected = palette.ordinal,
                        ) { updateColorScheme(SettingsPalette.entries[it]) }
                    }
                }
                Page.DIAGNOSTICS -> {
                    SettingsGroup(colors) {
                        SettingsRow(
                            colors, stringResource(Export.REPORT.title),
                            stringResource(if (exporting == Export.REPORT) R.string.report_exporting else R.string.report_contents),
                            icon = SettingsIcon.DIAGNOSTICS, enabled = exporting == null && restarting == null,
                            onClick = { export(Export.REPORT, includeLogs) },
                        )
                        SettingsDivider(colors)
                        SettingsRow(
                            colors, stringResource(Export.APKS.title),
                            stringResource(if (exporting == Export.APKS) R.string.report_exporting else R.string.apks_contents),
                            icon = SettingsIcon.DIAGNOSTICS, enabled = exporting == null && restarting == null,
                            onClick = { export(Export.APKS) },
                        )
                        SettingsDivider(colors)
                        SettingsToggle(
                            stringResource(R.string.report_include_logs), stringResource(R.string.report_logs_help),
                            includeLogs, enabled = exporting == null,
                        ) { includeLogs = it }
                    }
                }
                Page.CONTRIBUTORS -> ContributorsContent(colors)
            }
        }
    }

    @Composable
    private fun GridAppearance(colors: SettingsColors) {
        var appearance by remember { mutableStateOf(PanelSettings.appearance(this)) }
        val numberFormat = remember(resources.configuration.locales[0]) {
            java.text.NumberFormat.getNumberInstance(resources.configuration.locales[0]).apply {
                maximumFractionDigits = 1
            }
        }
        fun save() {
            val requested = appearance
            saveSetting({ PanelSettings.setAppearance(applicationContext, requested) }) {
                if (appearance == requested) appearance = PanelSettings.appearance(applicationContext)
            }
        }
        SettingsGroup(colors, stringResource(R.string.grid_corners)) {
            listOf("1×1", "2×1", "1×2", "2×2", "4×1", "4×2").forEachIndexed { index, size ->
                if (index > 0) SettingsDivider(colors)
                val radius = appearance.radiusPercent(index)
                val value = if (radius < 0) {
                    stringResource(R.string.grid_system_radius)
                } else {
                    stringResource(
                        R.string.grid_radius_percent,
                        numberFormat.format(radius.toDouble()),
                    )
                }
                SettingsRow(colors, size, value = value)
                Slider(
                    value = if (radius < 0) -5f else radius, valueRange = -5f..100f,
                    steps = 20,
                    onValueChange = {
                        appearance = appearance.withRadiusPercent(index, (it / 5).roundToInt() * 5)
                    },
                    onValueChangeFinished = ::save,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp),
                )
            }
        }
        SettingsGroup(colors) {
            SettingsRow(colors, stringResource(R.string.grid_icon_scale),
                value = stringResource(R.string.grid_scale_percent, appearance.iconPercent()))
            Slider(
                value = appearance.iconPercent().toFloat(), valueRange = 75f..150f, steps = 14,
                onValueChange = {
                    appearance = PanelSettings.Appearance(appearance.radii(), (it / 5).roundToInt() * 5)
                },
                onValueChangeFinished = ::save,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp),
            )
        }
        SettingsGroup(colors) {
            SettingsRow(colors, stringResource(R.string.grid_reset_appearance), onClick = {
                val previous = appearance
                val defaults = PanelSettings.defaultAppearance()
                appearance = defaults
                saveSetting({ PanelSettings.resetAppearance(applicationContext) }) {
                    if (appearance == defaults) appearance = previous
                }
            })
        }
    }

    @Composable
    private fun RestartMenu(colors: SettingsColors, modifier: Modifier, dockSpace: Dp) {
        var show by remember { mutableStateOf(false) }
        var target by rememberSaveable { mutableStateOf<Restart?>(null) }
        var pendingTarget by remember { mutableStateOf<Restart?>(null) }
        var confirm by rememberSaveable { mutableStateOf(false) }
        var confirmed by remember { mutableStateOf(false) }
        val buttonAnchor = rememberPreciseClickState()
        var buttonBounds by remember { mutableStateOf<IntRect?>(null) }
        val popupPosition = remember(buttonBounds) { choicePopupPosition(buttonBounds, fromButton = true) }
        Box(modifier.preciseClickAnchor(buttonAnchor).onGloballyPositioned { buttonBounds = popupBounds(it) }) {
            IconButton(onClick = { show = !show }, enabled = restarting == null && exporting == null && target == null && pendingTarget == null,
                material = true) {
                Icon(painterResource(R.drawable.ic_dashboard_restart), stringResource(R.string.restart_group),
                    Modifier.size(22.dp), tint = colors.accent)
            }
            WindowListPopup(show = show, minWidth = 224.dp,
                alignment = PopupPositionProvider.Align.End, preciseClickState = buttonAnchor,
                popupPositionProvider = popupPosition, enableWindowDim = false,
                materialBlur = true, materialEffect = true, onDismissRequest = { show = false },
                onDismissFinished = {
                    pendingTarget?.let {
                        target = it
                        pendingTarget = null
                        confirm = true
                    }
                }) {
                ListPopupColumn {
                    Restart.entries.forEachIndexed { index, item ->
                        DropdownImpl(DropdownItem(text = stringResource(item.title)), Restart.entries.size,
                            isSelected = false, index = index) {
                            pendingTarget = item
                            show = false
                        }
                    }
                }
            }
        }
        val backdrop = LocalDashboardBackdrop.current?.takeIf { isRuntimeShaderSupported() }
        val selected = target
        OverlayDialog(
            show = confirm,
            title = selected?.let { stringResource(it.title) },
            summary = selected?.let { stringResource(it.description) },
            backgroundModifier = if (backdrop == null) Modifier else Modifier.couiMaterialBlur(
                backdrop = backdrop, style = MaterialBlurDefaults.dialog(COUITheme.colorScheme.isDark),
            ),
            backgroundColor = if (backdrop == null) DialogDefaults.backgroundColor() else Color.Transparent,
            materialStroke = backdrop != null,
            renderInRootScaffold = false,
            outsideMargin = DpSize(
                DialogDefaults.outsideMargin.width,
                DialogDefaults.outsideMargin.height + dockSpace,
            ),
            onDismissRequest = { confirm = false },
            onDismissFinished = {
                if (confirmed && selected != null) restart(selected)
                confirmed = false
                target = null
            },
        ) {
            DialogButtonBar(
                negative = DialogButtonBarAction(stringResource(android.R.string.cancel)) { confirm = false },
                positive = DialogButtonBarAction(stringResource(R.string.restart_confirm)) {
                    confirmed = true
                    confirm = false
                },
            )
        }
    }

    @Composable
    private fun LanguageMenu(colors: SettingsColors) {
        val manager = getSystemService(LocaleManager::class.java)
        val current = manager.applicationLocales[0]
        val locales = remember {
            val supported = LocaleConfig(this).supportedLocales ?: LocaleList.getEmptyLocaleList()
            List(supported.size()) { supported[it] }
        }
        val choices = listOf(stringResource(R.string.dashboard_language_system)) + locales.map { locale ->
            locale.getDisplayName(locale).replaceFirstChar { it.titlecase(locale) }
        }
        OverlayDropdownMenu(
            colors, stringResource(R.string.dashboard_language), SettingsIcon.LANGUAGE,
            choices, selected = locales.indexOf(current) + 1,
        ) { index ->
            manager.applicationLocales = if (index == 0) LocaleList.getEmptyLocaleList()
            else LocaleList(locales[index - 1])
        }
    }

    @Composable
    private fun OverlayDropdownMenu(
        colors: SettingsColors,
        title: String,
        icon: SettingsIcon,
        choices: List<String>,
        selected: Int,
        onSelect: (Int) -> Unit,
    ) = ChoiceOverlay(colors, title, choices.map { DropdownItem(text = it) }, selected, icon, onSelect)

    @Composable
    private fun ChoiceOverlay(
        colors: SettingsColors,
        title: String,
        choices: List<DropdownItem>,
        selected: Int,
        icon: SettingsIcon? = null,
        onSelect: (Int) -> Unit,
    ) {
        var expanded by remember { mutableStateOf(false) }
        var pendingChoice by remember { mutableStateOf<Int?>(null) }
        val rowAnchor = rememberPreciseClickState()
        var rowBounds by remember { mutableStateOf<IntRect?>(null) }
        val popupPosition = remember(rowBounds) { choicePopupPosition(rowBounds, fromButton = false) }
        Box(Modifier.fillMaxWidth().preciseClickAnchor(rowAnchor).onGloballyPositioned { rowBounds = popupBounds(it) }) {
            SettingsRow(colors, title, icon = icon, value = choices.getOrNull(selected)?.text, dropdown = true,
                onClick = { if (pendingChoice == null) expanded = true })
            OverlayListPopup(
                show = expanded,
                alignment = PopupPositionProvider.Align.End,
                preciseClickState = rowAnchor,
                popupPositionProvider = popupPosition,
                minWidth = 192.dp,
                renderInRootScaffold = false,
                materialBlur = true,
                materialEffect = true,
                onDismissRequest = { expanded = false },
                onDismissFinished = {
                    val choice = pendingChoice
                    pendingChoice = null
                    if (choice != null && choice != selected) onSelect(choice)
                },
            ) {
                ListPopupColumn {
                    choices.forEachIndexed { index, item ->
                        DropdownImpl(item, choices.size, isSelected = index == selected,
                            index = index) {
                            pendingChoice = index
                            expanded = false
                        }
                    }
                }
            }
        }
    }

    private fun popupBounds(coordinates: LayoutCoordinates): IntRect {
        val bounds = coordinates.boundsInWindow()
        return IntRect(bounds.left.roundToInt(), bounds.top.roundToInt(),
            bounds.right.roundToInt(), bounds.bottom.roundToInt())
    }

    private fun choicePopupPosition(source: IntRect?, fromButton: Boolean): PopupPositionProvider =
        object : PopupPositionProvider {
            override fun getMargins() = PaddingValues(8.dp)

            override fun calculatePosition(
                anchorBounds: IntRect,
                windowBounds: IntRect,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
                popupMargin: IntRect,
                alignment: PopupPositionProvider.Align,
            ): IntOffset {
                val anchor = source ?: anchorBounds
                val left = if (layoutDirection == LayoutDirection.Ltr) anchor.right - popupContentSize.width
                    else anchor.left
                val top = if (fromButton) anchor.top
                    else anchor.top + (anchor.height - popupContentSize.height) / 2
                val minX = windowBounds.left + popupMargin.left
                val maxX = windowBounds.right - popupMargin.right - popupContentSize.width
                val minY = windowBounds.top + popupMargin.top
                val maxY = windowBounds.bottom - popupMargin.bottom - popupContentSize.height
                return IntOffset(left.coerceIn(minX, maxX.coerceAtLeast(minX)),
                    top.coerceIn(minY, maxY.coerceAtLeast(minY)))
            }
        }

    private fun LazyListScope.HomeContent(colors: SettingsColors, connected: Boolean) {
        item("hero") {
            YamadaHero(version, colors.palette)
        }
        item("status") {
            SettingsGroup(colors, stringResource(R.string.dashboard_status)) {
                SettingsRow(colors, "LSPosed",
                    summary = if (!connected) stringResource(R.string.lsposed_help) else null,
                    value = stringResource(if (connected) R.string.lsposed_connected else R.string.lsposed_disconnected))
            }
        }
        item("device") {
            SettingsGroup(colors, stringResource(R.string.dashboard_device)) {
                val model = Build.MODEL
                val device = if (model.startsWith(Build.MANUFACTURER, ignoreCase = true)) model
                    else "${Build.MANUFACTURER} $model"
                SettingsRow(colors, stringResource(R.string.dashboard_model), value = device)
                SettingsDivider(colors)
                SettingsRow(colors, "Android", value = "${Build.VERSION.RELEASE} · API ${Build.VERSION.SDK_INT}")
                SettingsDivider(colors)
                SettingsRow(colors, stringResource(R.string.dashboard_firmware), summary = Build.DISPLAY)
            }
        }
    }

    private fun LazyListScope.AboutContent(colors: SettingsColors, anchor: @Composable (Page) -> Modifier, openPage: (Page) -> Unit) {
        item("settings") {
            SettingsGroup(colors) {
                SettingsToggle(stringResource(R.string.module_master_switch), null, moduleEnabled, onChange = ::updateModuleEnabled)
                SettingsDivider(colors)
                SettingsRow(colors, stringResource(R.string.customizer_settings), icon = SettingsIcon.SETTINGS,
                    modifier = anchor(Page.SETTINGS), onClick = { openPage(Page.SETTINGS) })
                SettingsDivider(colors)
                SettingsRow(colors, stringResource(R.string.dashboard_export_diagnostics), icon = SettingsIcon.DIAGNOSTICS,
                    modifier = anchor(Page.DIAGNOSTICS), onClick = { openPage(Page.DIAGNOSTICS) })
            }
        }
        item("contributors") {
            SettingsGroup(colors, stringResource(R.string.dashboard_authors)) {
                SettingsRow(colors, stringResource(R.string.dashboard_contributors), icon = SettingsIcon.ABOUT,
                    modifier = anchor(Page.CONTRIBUTORS), onClick = { openPage(Page.CONTRIBUTORS) })
            }
        }
        item("links") {
            SettingsGroup(colors) {
                SettingsRow(colors, stringResource(R.string.dashboard_telegram), icon = SettingsIcon.TELEGRAM,
                    onClick = { openDashboardLink("https://t.me/CherryPickIcons") })
                SettingsDivider(colors)
                SettingsRow(colors, "Kostubet Topics", icon = SettingsIcon.TELEGRAM,
                    onClick = { openDashboardLink("https://t.me/KostubetTopics") })
                SettingsDivider(colors)
                SettingsRow(colors, stringResource(R.string.dashboard_repository), icon = SettingsIcon.REPOSITORY,
                    onClick = { openDashboardLink("https://github.com/immorgue/immo.yamada") })
            }
        }
        item("version") {
            SettingsGroup(colors, stringResource(R.string.dashboard_version_group)) {
                SettingsRow(colors, stringResource(R.string.customizer_version), value = version)
                SettingsDivider(colors)
                SettingsRow(colors, stringResource(R.string.dashboard_build), value = appInfo.longVersionCode.toString())
                SettingsDivider(colors)
                SettingsRow(colors, stringResource(R.string.dashboard_donate),
                    onClick = { openDashboardLink("https://pay.cloudtips.ru/p/e6230fb4") })
            }
        }
    }

    @Composable
    private fun ContributorsContent(colors: SettingsColors) {
        SettingsGroup(colors, stringResource(R.string.dashboard_project_contributors)) {
            SettingsRow(colors, "immorgue", avatar = R.drawable.contributor_immorgue)
            SettingsDivider(colors)
            SettingsRow(colors, "Seraphim", avatar = R.drawable.contributor_seraphim)
        }
        SettingsGroup(colors, stringResource(R.string.dashboard_project_helpers)) {
            SettingsRow(colors, "Kostubet", summary = "UI source code")
        }
    }

    @Composable
    private fun ModulesContent(
        colors: SettingsColors, connected: Boolean, query: String, anchor: @Composable (Page) -> Modifier, openPage: (Page) -> Unit,
    ) {
        val gridTitle = stringResource(R.string.control_centre)
        val gridSummary = stringResource(R.string.control_centre_summary)
        val widgetTitle = stringResource(R.string.lock_screen_widgets)
        val widgetSummary = stringResource(R.string.widgets_summary)
        val appearanceTitle = stringResource(R.string.grid_appearance)
        val appearanceSummary = stringResource(R.string.grid_appearance_help)
        val terms = remember(query) { query.trim().split(Regex("\\s+")).filter(String::isNotEmpty) }
        fun matches(title: String, summary: String) = terms.all { "$title $summary".contains(it, ignoreCase = true) }
        val grid = matches(gridTitle, gridSummary)
        val widgets = matches(widgetTitle, widgetSummary)
        val appearance = terms.isNotEmpty() && matches(appearanceTitle, appearanceSummary)
        if (grid || widgets || appearance) {
            SettingsGroup(colors) {
                if (grid) SettingsRow(colors, gridTitle, gridSummary, icon = SettingsIcon.GRID,
                    modifier = anchor(Page.GRID), onClick = { openPage(Page.GRID) })
                if (widgets) {
                    if (grid) SettingsDivider(colors)
                    SettingsRow(colors, widgetTitle,
                        if (widgetCount > 0) pluralStringResource(R.plurals.widgets_configured, widgetCount, widgetCount)
                        else widgetSummary,
                        icon = SettingsIcon.WIDGETS, modifier = anchor(Page.WIDGETS), onClick = { openPage(Page.WIDGETS) })
                }
                if (appearance) {
                    if (grid || widgets) SettingsDivider(colors)
                    SettingsRow(colors, appearanceTitle, appearanceSummary, modifier = anchor(Page.GRID_APPEARANCE), onClick = { openPage(Page.GRID_APPEARANCE) })
                }
            }
        } else {
            SettingsNote(colors, stringResource(R.string.module_search_empty))
        }
        if (!connected && terms.isEmpty()) SettingsNote(colors, stringResource(R.string.lsposed_help))
    }

}

class CustomizerDetailActivity : CustomizerActivity()

private fun railIconLabel(icon: String): Int = when (icon) {
    "heart" -> R.string.grid_page_rail_icon_heart
    "music" -> R.string.grid_page_rail_icon_music
    "signal" -> R.string.grid_page_rail_icon_signal
    "star" -> R.string.grid_page_rail_icon_star
    "home" -> R.string.grid_page_rail_icon_home
    else -> R.string.grid_page_rail_icon_dot
}

private fun folderTileSizeLabel(size: String): Int = when (size) {
    "2x1" -> R.string.grid_folder_tile_size_2x1
    "2x2" -> R.string.grid_folder_tile_size_2x2
    "4x1" -> R.string.grid_folder_tile_size_4x1
    else -> R.string.grid_folder_tile_size_1x1
}

private fun railIconDrawable(icon: String): Int = when (icon) {
    "heart" -> R.drawable.ic_rail_heart
    "music" -> R.drawable.ic_rail_music
    "signal" -> R.drawable.ic_rail_signal
    "star" -> R.drawable.ic_rail_star
    "home" -> R.drawable.ic_rail_home
    else -> R.drawable.ic_rail_dot
}
