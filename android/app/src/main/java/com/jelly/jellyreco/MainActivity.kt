package com.jelly.jellyreco

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.jelly.jellyreco.ui.CollectionsScreen
import com.jelly.jellyreco.ui.DetailsScreen
import com.jelly.jellyreco.ui.Entry
import com.jelly.jellyreco.ui.FavouritesScreen
import com.jelly.jellyreco.ui.FolderScreen
import com.jelly.jellyreco.ui.ForYouScreen
import com.jelly.jellyreco.ui.GenreScreen
import com.jelly.jellyreco.ui.HomeScreen
import com.jelly.jellyreco.ui.Icon
import com.jelly.jellyreco.ui.JellyTheme
import com.jelly.jellyreco.ui.LibrariesScreen
import com.jelly.jellyreco.ui.LibraryScreen
import com.jelly.jellyreco.ui.LocalBackdrop
import com.jelly.jellyreco.ui.LocalEntry
import com.jelly.jellyreco.ui.LocalNavigator
import com.jelly.jellyreco.ui.LocalOverlays
import com.jelly.jellyreco.ui.LocalPalette
import com.jelly.jellyreco.ui.Navigator
import com.jelly.jellyreco.ui.OverlayHost
import com.jelly.jellyreco.ui.Overlays
import com.jelly.jellyreco.ui.Page
import com.jelly.jellyreco.ui.PersonScreen
import com.jelly.jellyreco.ui.SearchScreen
import com.jelly.jellyreco.ui.SettingsScreen
import com.jelly.jellyreco.ui.SignInFlow
import com.jelly.jellyreco.ui.Txt
import com.jelly.jellyreco.ui.glass
import com.jelly.jellyreco.ui.isFolderLibrary
import com.jelly.jellyreco.ui.liveGlass
import com.jelly.jellyreco.ui.press
import com.jelly.jellyreco.ui.safe
import com.jelly.jellyreco.ui.textStyle
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.coroutines.launch

/** The open pages, kept when the phone is turned. Another account starts with new ones. */
class Pages : ViewModel() {
    var account = -1; private set
    private var navigator = Navigator()
    fun of(now: Int): Navigator { if (now != account) { account = now; navigator = Navigator() }; return navigator }
}

class MainActivity : ComponentActivity() {
    private val pages: Pages by viewModels()

    private fun signInLink(i: Intent) { i.data?.takeIf { it.scheme == "jellyreco" && it.host == "auth" }?.let { App.model.anilist.cameBack(it); i.data = null } }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); signInLink(intent) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        signInLink(intent)
        val first = if (savedInstanceState == null) intent.getIntExtra("tab", 0) else -1
        setContent {
            val m = App.model
            val dark = when (m.settings.appearance) { "light" -> false; "dark" -> true; else -> isSystemInDarkTheme() }
            JellyTheme(dark) {
                Box(Modifier.fillMaxSize().background(LocalPalette.current.page)) {
                    val navigator = remember(m.account) { pages.of(m.account).also { if (first > 0) it.tab = first } }
                    val overlays = remember(m.account) { Overlays() }
                    CompositionLocalProvider(LocalNavigator provides navigator, LocalOverlays provides overlays) {
                        if (m.signingIn) { SignInFlow(); OverlayHost(null) } else Tabs(m, navigator)
                    }
                    // Over everything. Android's list of open apps doesn't show what's in the app then either.
                    com.jelly.jellyreco.ui.Lock(m.locked && m.client != null)
                    LaunchedEffect(m.settings.requireUnlock) { setRecentsScreenshotEnabled(!m.settings.requireUnlock) }
                    // Back in the app without libraries (the server wasn't reachable before, e.g. VPN off): try again.
                    LifecycleResumeEffect(m.account) { if (m.client != null && m.libraries.isEmpty()) m.scope.launch { m.refresh() } else m.library.refreshIfOlder(3); onPauseOrDispose { } }
                }
            }
        }
    }
}

private val TABS = listOf(
    "Home" to R.drawable.ic_home, "For You" to R.drawable.ic_wand, "Library" to R.drawable.ic_grid_view, "Search" to R.drawable.ic_search, "Settings" to R.drawable.ic_settings,
)

@Composable
private fun Tabs(m: AppModel, nav: Navigator) {
    val p = LocalPalette.current; val holder = rememberSaveableStateHolder(); val s = safe()
    val page = rememberLayerBackdrop(onDraw = { drawRect(p.page); drawContent() })
    val glass = if (liveGlass()) page else null
    LaunchedEffect(m.account) { if (m.user == null) m.refresh() }
    BackHandler(nav.stack.size > 1 || nav.tab != 0) { if (nav.stack.size > 1) nav.back() else nav.tab = 0 }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().layerBackdrop(page)) {
            AnimatedContent(nav.stack.last(), Modifier.fillMaxSize(), transitionSpec = { (fadeIn() + scaleIn(initialScale = 0.98f)) togetherWith fadeOut() }, contentKey = { it.key }, label = "page") { entry ->
                holder.SaveableStateProvider(entry.key) { CompositionLocalProvider(LocalEntry provides entry) { Show(entry, nav.stacks.indexOfFirst { entry in it }) } }
            }
        }
        CompositionLocalProvider(LocalBackdrop provides glass) {
            Row(
                Modifier.align(Alignment.BottomCenter).padding(bottom = maxOf(s.calculateBottomPadding(), 21.dp), start = 21.dp, end = 21.dp).widthIn(max = 398.dp).fillMaxWidth().height(62.dp).glass().padding(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TABS.forEachIndexed { i, (name, icon) ->
                    val on = i == nav.tab; val color = if (on) p.accent else p.text
                    Column(
                        Modifier.weight(1f).fillMaxHeight().press { nav.tap(i) }.semantics { selected = on }.then(if (on) Modifier.background(p.text.copy(alpha = if (p.dark) 0.16f else 0.08f), RoundedCornerShape(50)) else Modifier),
                        Arrangement.spacedBy(1.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
                    ) { Icon(icon, size = 28.dp, color = color); androidx.compose.foundation.text.BasicText(name, style = textStyle(11.sp, 500, color).copy(fontSize = 10.sp, lineHeight = 12.sp), maxLines = 1) }
                }
            }
        }
        OverlayHost(glass)
    }
}

@Composable
private fun Show(entry: Entry, tab: Int) = when (val p = entry.page) {
    Page.Root -> when (tab) { 0 -> HomeScreen(); 1 -> ForYouScreen(); 2 -> LibrariesScreen(); 3 -> SearchScreen(); else -> SettingsScreen() }
    is Page.Details -> DetailsScreen(p.item)
    is Page.Library -> if (p.library.collectionType == "livetv") com.jelly.jellyreco.ui.LiveTvScreen() else if (isFolderLibrary(p.library)) FolderScreen(p.library) else LibraryScreen(p.library, p.sort)
    is Page.Genre -> GenreScreen(p.name)
    is Page.Person -> PersonScreen(p.id, p.name)
    Page.Favourites -> FavouritesScreen()
    Page.Collections -> CollectionsScreen()
    Page.AnimeLists -> com.jelly.jellyreco.ui.AnimeListsScreen()
    is Page.TitleList -> com.jelly.jellyreco.ui.TitleListScreen(p.movies)
    Page.NotForMe -> com.jelly.jellyreco.ui.NotForMeScreen()
    is Page.Screen -> com.jelly.jellyreco.ui.Grouped { com.jelly.jellyreco.ui.Frame(p.title, actions = p.actions, content = p.content) }
    Page.LiveTv -> com.jelly.jellyreco.ui.LiveTvScreen()
}
