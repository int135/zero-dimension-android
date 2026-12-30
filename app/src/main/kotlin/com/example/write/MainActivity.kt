package com.example.write

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.WindowCompat
import androidx.compose.ui.platform.LocalContext
import com.example.ourworld.feature.ai.CreativeScreen
import com.example.ourworld.feature.ai.CreativeConfigScreen
import com.example.write.localai.AiConfigurationSheet
import com.example.write.localai.AiSettings
import com.example.write.localai.LocalModels
import com.example.write.translation.TranslationLibrary
import com.example.write.reader.ReaderScreen
import com.example.write.reader.CreativeBookshelf
import com.example.write.transfer.BackupScreen
import com.example.write.workspace.ChaptersScreen
import com.example.write.workspace.WorkspaceStore
import androidx.lifecycle.ViewModelProvider
import com.example.write.world.WorldDrafts
import com.example.write.world.WorldScreen
import com.example.write.contacts.ContactScreen
import com.example.write.contacts.ContactMailbox
import com.example.write.translation.TranslationModelSettings
import com.example.write.novel.NovelCutoff
import com.example.write.novel.NovelScreen
import com.example.write.novel.NovelFromChat

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val worldDrafts = ViewModelProvider(this)[WorldDrafts::class.java]
        val mailbox = ViewModelProvider(this)[ContactMailbox::class.java]
        val appearance = getSharedPreferences("write_appearance", MODE_PRIVATE)
        setContent {
            var preference by remember { mutableStateOf(appearance.getString("theme", null)) }
            var bodySize by remember { mutableStateOf(WriteBodySize.stored(appearance.getString(BODY_SIZE_PREFERENCE, null))) }
            val dark = resolveWriteDark(preference, isSystemInDarkTheme())
            val reveal = remember { ThemeReveal(window) }

            fun updateSystemBars(targetDark: Boolean) {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !targetDark
                    isAppearanceLightNavigationBars = !targetDark
                }
            }
            SideEffect {
                reveal.themeCommitted(dark)
                if (!reveal.isAnimating) updateSystemBars(dark)
            }
            DisposableEffect(reveal) { onDispose { reveal.dispose() } }
            WriteTheme(dark = dark, bodySize = bodySize) {
                WriteApp(worldDrafts, mailbox, dark, onExitHome = { finish() }, onBodySize = { size ->
                    bodySize = size
                    appearance.edit().putString(BODY_SIZE_PREFERENCE, size.key).apply()
                }) { origin ->
                    val nextDark = !dark
                    val oldPageColor = if (dark) nightPageSurface else daylightPalette.surface
                    reveal.run(origin, nextDark, oldPageColor.toArgb(), onFinished = { updateSystemBars(nextDark) }) {
                        preference = if (nextDark) "night" else "day"
                        appearance.edit().putString("theme", preference).apply()
                    }
                }
            }
        }
    }
}

private val trailSaver = listSaver<WriteTrail, String>(save = { it.save() }, restore = { WriteTrail.restore(it) })

@Composable
private fun WriteApp(
    worldDrafts: WorldDrafts,
    mailbox: ContactMailbox,
    dark: Boolean,
    onExitHome: () -> Unit,
    onBodySize: (WriteBodySize) -> Unit,
    onToggleTheme: (Offset?) -> Unit,
) {
    val app = LocalContext.current.applicationContext
    val store = remember(app) { WorkspaceStore(app) }
    val plotNotices=remember(app){ com.example.ourworld.feature.ai.CreativeStore.get(app).plotThresholdNotices }
    com.example.ourworld.feature.ai.PlotThresholdDialog(plotNotices)
    val shelf = rememberSaveableStateHolder()
    var shelfReset by rememberSaveable { mutableStateOf(0) }
    // 三个主页共享同一个返回栈入口，从工具页返回时保留之前点选的栏目。
    var homeTab by rememberSaveable { mutableStateOf(HomeTab.WORKS) }
    var trail by rememberSaveable(stateSaver = trailSaver) { mutableStateOf(WriteTrail()) }
    val here = trail.current
    var previousPlotPage by remember { mutableStateOf<Page?>(null) }
    androidx.compose.runtime.LaunchedEffect(here.page) {
        val previous=previousPlotPage
        previousPlotPage=here.page
        if (isPlotCrossing(previous,here.page)) {
            val creative=com.example.ourworld.feature.ai.CreativeStore.get(app)
            creative.plotCopy()?.let { creative.plotSync.request(it) }
        }
    }

    var novelCutoff by remember(here) { mutableStateOf<NovelCutoff?>(null) }
    val back: () -> Unit = {
        if (trail.current == here) {
            // The studio flushes drafts before this callback, even at the launcher root.
            if (trail.hasParent) trail = trail.back() else onExitHome()
        }
    }
    fun go(next: Route) {
        if (trail.current != here) return
        if (next.page == Page.SHELF) homeTab = HomeTab.WORKS
        trail = trail.open(next)
    }

    androidx.compose.runtime.LaunchedEffect(here.page, homeTab) {
        // Upgrade the previous saved four-card landing to the real editor.
        if (here.page == Page.SHELF && homeTab == HomeTab.CREATE) {
            homeTab = HomeTab.WORKS
            go(Route(Page.STUDIO))
        }
    }
    val exitGuard = remember(here) { DrawerExitGuard() }
    // 全局导航只标识所属栏目，点按任一图标都返回该栏首页。
    val currentTab = when (here.page) {
        Page.SHELF -> homeTab
        Page.EDIT, Page.READ -> HomeTab.WORKS
        Page.CONTACTS, Page.STUDIO, Page.WORLD, Page.NOVEL, Page.CREATIVE_CONFIG, Page.WORLD_CONFIG, Page.STYLE_CONFIG -> HomeTab.CREATE
        Page.SETTINGS, Page.TRANSFER -> HomeTab.PERSONAL
    }
    fun fromDrawer(next: Route) {
        if (next.page != here.page) exitGuard.navigate { go(next) }
    }

    // Drawer-only settings and chapters retain the creative window background, not a swipe slot.
    val creativeSurface = here.page in creativePages || here.page in configPages || here.page == Page.NOVEL
    WritePageSurface(creative = creativeSurface) {
        WriteDrawer(
            librarySelected = (here.page == Page.SHELF && homeTab == HomeTab.WORKS) ||
                here.page == Page.EDIT || here.page == Page.READ,
            contactsSelected = here.page == Page.CONTACTS,
            studioSelected = here.page == Page.STUDIO,
            worldSelected = here.page == Page.WORLD,
            creativeConfigSelected = here.page in configPages,
            onLibrary = { exitGuard.navigate { shelfReset++; go(Route(Page.SHELF)) } },
            onContacts = { fromDrawer(Route(Page.CONTACTS)) },
            onStudio = { fromDrawer(Route(Page.STUDIO)) },
            onWorld = { fromDrawer(Route(Page.WORLD)) },
            onCreativeConfig = { fromDrawer(Route(it)) },
            configPage = here.page,
            onSettings = { fromDrawer(Route(Page.SETTINGS)) },
            darkTheme = dark,
            onToggleTheme = onToggleTheme,
            bottomBar = {
                HomeTabs(currentTab) { tab ->
                    // A tap on the already-open launcher studio is not navigation: leave
                    // the in-flight draft, focus and model work alone.
                    if (tab == HomeTab.CREATE && here == Route(Page.STUDIO)) return@HomeTabs
                    // 和侧栏共用保存流程，保存失败时仍停留在原稿件。
                    exitGuard.navigate {
                        if (trail.current == here) {
                            if (tab == HomeTab.CREATE) {
                                // The pencil opens the editor itself, not a second launcher.
                                if (here.page != Page.STUDIO || here.chapter != null) trail = trail.open(Route(Page.STUDIO))
                            } else {
                                homeTab = tab
                                if (tab == HomeTab.WORKS) shelfReset++
                                if (here.page != Page.SHELF) trail = trail.open(Route(Page.SHELF))
                            }
                        }
                    }
                }
            },
        ) { openMenu ->
            // Drawer Back takes precedence; when closed the editor can still intercept Back to flush.
            BackHandler(enabled = trail.hasParent && !LocalWriteDrawerIsOpen.current, onBack = back)
            val section = creativePages.indexOf(here.page)
            val pick: (Page) -> Unit = { next ->
                if (here.page in configPages && next == Page.STUDIO) {
                    fromDrawer(Route(Page.STUDIO)) // Empty settings can still open the editor.
                } else if (section >= 0 && next != here.page && next in creativePages) {
                    exitGuard.navigate { if (trail.current == here) trail = trail.creativePeer(next) }
                }
            }
            val nav = if (creativeSurface) CreativeNav(here.page, openMenu, pick) { fromDrawer(Route(Page.NOVEL)) } else null
            CompositionLocalProvider(LocalDrawerExitGuard provides exitGuard) {
                Box(Modifier.fillMaxSize()) {
                    CompositionLocalProvider(LocalCreativeNav provides nav) {
                        key(here) {
                            when (here.page) {
                                Page.SHELF -> when (homeTab) {
                                    // The creative source remains read/write; this entrance only reads it.
                                    HomeTab.WORKS -> key(shelfReset) { CreativeBookshelf(openMenu) }
                                    HomeTab.CREATE -> Unit // restored legacy entry redirects above
                                    HomeTab.PERSONAL -> shelf.SaveableStateProvider(homeTab.name) {
                                        SettingsDestination(back, onBodySize,
                                            onBackup = { go(Route(Page.TRANSFER)) }, onOpenMenu = openMenu)
                                    }
                                }
                                Page.EDIT -> ChaptersScreen(
                                    store = store,
                                    bookId = here.book,
                                    // The directory's explicit “书库” button always leaves the book, even after 编辑此章.
                                    onBack = { go(Route(Page.SHELF)) },
                                    onOpenReader = { go(Route(Page.READ, here.book, it)) },
                                    onOpenCreative = { go(Route(Page.STUDIO, here.book, it)) },
                                    initialChapterId = here.chapter,
                                )
                                Page.READ -> ReaderScreen(
                                    store = store,
                                    bookId = here.book,
                                    chapterId = here.chapter,
                                    onBack = back,
                                    onEdit = { book, chapter -> go(Route(Page.EDIT, book, chapter)) },
                                )
                                Page.CONTACTS -> shelf.SaveableStateProvider("role-contacts") { ContactScreen(mailbox) }
                                Page.STUDIO -> CreativeScreen(
                                    onBack = back,
                                    chapterId = here.chapter,
                                    onNovel = { novelCutoff = it },
                                )
                                Page.WORLD -> WorldScreen(worldDrafts, onOpenMenu = openMenu,
                                    onNovel = { novelCutoff = it })
                                Page.CREATIVE_CONFIG, Page.WORLD_CONFIG, Page.STYLE_CONFIG ->
                                    CreativeConfigScreen(here.page, openMenu, back)
                                Page.NOVEL -> NovelScreen(onOpenMenu = openMenu)
                                Page.SETTINGS -> SettingsDestination(back, onBodySize,
                                    onBackup = { go(Route(Page.TRANSFER)) })
                                Page.TRANSFER -> BackupScreen(onBack = back)
                            }
                        }
                    }
                }
                novelCutoff?.let { NovelFromChat(it, onClose = { novelCutoff = null }) }
            }
        }
    }
}

// 个人主页和侧栏设置共用配置入口与对话框。
@Composable
private fun SettingsDestination(
    onBack: () -> Unit,
    onBodySize: (WriteBodySize) -> Unit,
    onBackup: () -> Unit,
    onOpenMenu: (() -> Unit)? = null,
) {
    var showModels by rememberSaveable { mutableStateOf(false) }
    var showTranslationModels by rememberSaveable { mutableStateOf(false) }
    // 返回设置时分别刷新两个来源，翻译不沿用创作的 API 或本机选择。
    val app = LocalContext.current.applicationContext
    val summaries by produceState<Pair<String?, String?>?>(null, app, showModels, showTranslationModels) {
        if (!showModels && !showTranslationModels) {
            val profile = AiSettings.read(app)
            val writing = if (profile.enabled) "创作 · API · " + profile.model
                else LocalModels.info(app)?.let { "创作 · 本机 · " + it.name }
            val translation = TranslationLibrary(app).options().selected?.name
            value = writing to translation
        }
    }
    WriteSettings(
        onBack = onBack,
        bodySize = LocalWriteBodySize.current,
        onBodySize = onBodySize,
        onModels = { showModels = true },
        onTranslationModels = { showTranslationModels = true },
        onBackup = onBackup,
        onOpenMenu = onOpenMenu,
        writingSummary = summaries?.first,
        translationSummary = summaries?.second,
    )
    if (showModels) AiConfigurationSheet(onClose = { showModels = false })
    if (showTranslationModels) TranslationModelSettings(onClose = { showTranslationModels = false })
}

internal fun isPlotCrossing(from:Page?,to:Page):Boolean =
    from==Page.STUDIO && to==Page.WORLD || from==Page.WORLD && to==Page.STUDIO
