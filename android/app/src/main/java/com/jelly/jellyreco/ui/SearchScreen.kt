package com.jelly.jellyreco.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jelly.jellyreco.App
import com.jelly.jellyreco.R
import com.jelly.jellyreco.data.Item
import com.jelly.jellyreco.data.ServerProblem
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay

private class Search {
    val text = TextFieldState()
    /** Movies, shows, episodes, collections, people. */
    var found by mutableStateOf<List<List<Item>>>(List(5) { emptyList() })
    var genres by mutableStateOf<List<Item>>(emptyList())
    var genre by mutableStateOf<String?>(null)
    var searching by mutableStateOf(false)
    var done by mutableStateOf<Pair<String, String?>?>(null)
}

@Composable
fun SearchScreen() {
    val m = App.model; val nav = LocalNavigator.current; val p = LocalPalette.current
    val s = LocalEntry.current.keep("search") { Search() }
    val text = s.text.text.toString().trim()
    LaunchedEffect(Unit) { if (s.genres.isEmpty()) try { s.genres = m.client?.genres(listOf("Movie", "Series")).orEmpty() } catch (_: ServerProblem) {} }
    LaunchedEffect(text, s.genre) {
        if (text.isEmpty()) { s.searching = false; return@LaunchedEffect }
        if (s.done == text to s.genre) return@LaunchedEffect
        // Searching from the first letter: "No results" doesn't flash while typing.
        s.searching = true
        delay(300)
        val c = m.client ?: return@LaunchedEffect
        val g = s.genre
        suspend fun or(get: suspend () -> List<Item>) = try { get() } catch (_: ServerProblem) { emptyList() }
        s.found = coroutineScope {
            listOf(
                async { or { c.search(text, "Movie", genre = g) } }, async { or { c.search(text, "Series", genre = g) } }, async { or { c.search(text, "Episode", 30, g) } },
                async { or { c.search(text, "BoxSet", 20, g) } }, async { or { c.searchPeople(text) } },
            ).awaitAll()
        }
        s.done = text to g; s.searching = false
    }
    Frame("Search") { padding ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = padding, verticalArrangement = Arrangement.spacedBy(24.dp)) {
            item { Box(Modifier.padding(horizontal = 16.dp).fillMaxWidth().background(p.card, RoundedCornerShape(50))) { Field(s.text, "Movies, shows, episodes, people", action = ImeAction.Search) } }
            if (text.isEmpty()) {
                item { Bar { Dropdown("Categories", R.drawable.ic_filter, s.genres.isNotEmpty()) { s.genres.map { g -> MenuItem(g.name) { nav.open(Page.Genre(g.name)) } } } } }
                item { Empty("Search your server", R.drawable.ic_search, "Movies, shows, episodes, collections and people. Pick a category to browse it.") }
            } else {
                item {
                    Bar {
                        Dropdown(s.genre ?: "Any category", R.drawable.ic_filter) {
                            listOf(MenuItem("Any category", checked = s.genre == null) { s.genre = null }, MenuLine) + s.genres.map { g -> MenuItem(g.name, checked = s.genre == g.name) { s.genre = g.name } }
                        }
                    }
                }
                val like = s.genres.filter { it.name.contains(text, true) }.take(5)
                if (like.isNotEmpty()) item {
                    Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
                        Txt("Categories", size = 20.sp, weight = 700)
                        like.forEach { g -> Txt("Browse ${g.name}", Modifier.press { nav.open(Page.Genre(g.name)) }.padding(vertical = 4.dp), 15.sp, 600, p.accent) }
                    }
                }
                val (movies, shows, episodes, collections, people) = s.found
                item { Column(verticalArrangement = Arrangement.spacedBy(24.dp)) { Shelf("Movies", movies); Shelf("Shows", shows); Shelf("Episodes", episodes, landscape = true); Shelf("Collections", collections) } }
                if (people.isNotEmpty()) item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Heading("People")
                        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            items(people, key = { it.id }) { PersonCard(it.id, it.name, it.images["Primary"]?.let { t -> m.client?.image(it.id, tag = t, width = 240) }) }
                        }
                    }
                }
                if (!s.searching && s.found.all { it.isEmpty() }) item { Empty("No results for “$text”", R.drawable.ic_search, "Check the spelling or try a new search.") }
            }
        }
    }
}
