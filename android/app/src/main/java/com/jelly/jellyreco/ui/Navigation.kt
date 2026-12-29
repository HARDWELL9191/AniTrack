package com.jelly.jellyreco.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Rect
import com.jelly.jellyreco.data.Item

/** Where a tap leads (the iPhone's ItemLink, LibraryLink, GenreLink, PersonLink and ScreenLink). */
sealed interface Page {
    data object Root : Page
    data class Details(val item: Item) : Page
    data class Library(val library: Item, val sort: LibrarySort = LibrarySort.Name) : Page
    data class Genre(val name: String) : Page
    data class Person(val id: String, val name: String) : Page
    data object Favourites : Page
    data object Collections : Page
    data object AnimeLists : Page
    data class TitleList(val movies: Boolean) : Page
    data object NotForMe : Page
    data object LiveTv : Page
    /** A page that's only reached from another one: settings and the dashboard. */
    class Screen(val title: String, val actions: @Composable RowScope.() -> Unit = {}, val content: @Composable (PaddingValues) -> Unit) : Page
}

/** An open page. What it loaded stays with it, so going back shows it at once, at the same spot. */
class Entry(val page: Page, val key: String) {
    private val kept = HashMap<String, Any>()
    @Suppress("UNCHECKED_CAST") fun <T : Any> keep(name: String, make: () -> T): T = kept.getOrPut(name, make) as T
}

/** `title` null: the page draws its own top, with only the button over it. */
class SheetPage(val title: String?, val done: String, val rise: Rise, val left: @Composable () -> Unit, val content: @Composable (PaddingValues, close: () -> Unit) -> Unit) { var open by mutableStateOf(false); var shown = false }

/** The tabs, each with its own pages on top of each other. */
class Navigator {
    var tab by mutableIntStateOf(0)
    private var count = 0
    private fun entry(p: Page) = Entry(p, "${count++}")
    val stacks = List(5) { mutableStateListOf(entry(Page.Root)) }
    val stack get() = stacks[tab]
    fun open(p: Page) { sheets.clear(); stack += entry(p) }
    /** Pages that slid up over everything, each on top of the one before; kept when the phone is turned. */
    val sheets = mutableStateListOf<SheetPage>()
    fun sheet(title: String?, done: String = "Done", rise: Rise = Rise.Full, left: @Composable () -> Unit = {}, content: @Composable (PaddingValues, () -> Unit) -> Unit) { sheets += SheetPage(title, done, rise, left, content) }
    fun back() { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
    /** Tapping the tab you're on goes back to its first page. */
    fun tap(t: Int) { if (t == tab) while (stack.size > 1) back() else tab = t }
}
val LocalNavigator = staticCompositionLocalOf<Navigator> { error("no navigator") }
val LocalEntry = compositionLocalOf<Entry> { error("no page") }

// Menus

sealed interface MenuPart
data class MenuItem(val text: String, val icon: Int? = null, val detail: String? = null, val checked: Boolean = false, val red: Boolean = false, val onClick: () -> Unit) : MenuPart
data class MenuTitle(val text: String) : MenuPart
data object MenuLine : MenuPart
/** `lifted`: what was held, drawn again over the page while its menu is open. */
class Menu(val anchor: Rect, val parts: List<MenuPart>, val lifted: androidx.compose.ui.graphics.layer.GraphicsLayer? = null)

class Overlays {
    var menu by mutableStateOf<Menu?>(null)
}
val LocalOverlays = staticCompositionLocalOf { Overlays() }
