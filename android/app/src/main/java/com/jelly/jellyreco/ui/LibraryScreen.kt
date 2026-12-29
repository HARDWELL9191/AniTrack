package com.jelly.jellyreco.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.jelly.jellyreco.App
import com.jelly.jellyreco.R
import com.jelly.jellyreco.data.Item
import com.jelly.jellyreco.data.signIn
import com.jelly.jellyreco.player.PlayerActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun LibraryScreen(padding: PaddingValues) {
    val session by App.session.collectAsStateWithLifecycle()
    if (session == null) SignInPage(padding) else Browse(padding, session!!.userId)
}

/** Opens a video from the phone. */
@Composable
fun rememberFileOpener(backup: Boolean = false): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let { context.startActivity(PlayerActivity.file(context, it, backup)) }
    }
    // Some phones don't know .mkv as a video.
    return { launcher.launch(arrayOf("video/*", "application/x-matroska", "application/octet-stream")) }
}

@Composable
private fun SignInPage(padding: PaddingValues) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val server = rememberTextFieldState()
    val name = rememberTextFieldState()
    // Not kept when the system restarts the app.
    val password = remember { TextFieldState() }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val open = rememberFileOpener()

    fun go() {
        busy = true; problem = null
        scope.launch {
            runCatching { signIn(App.store.device, server.text.toString(), name.text.toString().trim(), password.text.toString()) }
                .onSuccess { App.signedIn(it) }
                .onFailure { problem = it.message ?: "Signing in didn't work." }
            busy = false
        }
    }
    // Android 17 asks before apps may reach servers at home. Whatever the answer, signing in is tried.
    val network = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { go() }
    val start = {
        if (!busy) {
            if (Build.VERSION.SDK_INT >= 37 && context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED)
                network.launch(Manifest.permission.ACCESS_LOCAL_NETWORK) else go()
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding).padding(horizontal = 16.dp), Arrangement.spacedBy(16.dp)) {
        Title("Library")
        Group("Your Jellyfin server") {
            Field(server, "Server address", type = KeyboardType.Uri)
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(p.line))
            Field(name, "User name")
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(p.line))
            Field(password, "Password", secret = true, action = ImeAction.Done, onDone = start)
        }
        problem?.let { Txt(it, Modifier.padding(horizontal = 14.dp), 14.sp, color = p.red) }
        TextButton(if (busy) "Signing in…" else "Sign in", start, Modifier.fillMaxWidth(), ButtonKind.Accent, !busy && server.text.isNotBlank() && name.text.isNotBlank())
        Group("Without a server") { RowItem("Open a video from this phone", R.drawable.ic_folder_open, chevron = true, onClick = open) }
    }
}

@Composable
private fun Browse(padding: PaddingValues, user: String) {
    val p = LocalPalette.current
    val context = LocalContext.current
    val open = rememberFileOpener()
    val path = remember(user) { mutableStateListOf<Item>() }
    val typed = rememberSaveable(user, saver = TextFieldState.Saver) { TextFieldState() }
    val search = typed.text.toString()
    var items by remember(user) { mutableStateOf<List<Item>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    val here = path.lastOrNull()
    BackHandler(path.isNotEmpty() || search.isNotEmpty()) { if (search.isNotEmpty()) typed.clearText() else path.removeAt(path.lastIndex) }

    LaunchedEffect(user, here?.id, search, attempt) {
        val client = App.client() ?: return@LaunchedEffect
        items = null; problem = null
        val text = search.trim()
        if (text.isNotEmpty()) delay(350)
        runCatching { if (text.isNotEmpty()) client.search(text) else if (here == null) client.libraries() else client.children(here) }
            .onSuccess { items = it }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; problem = it.message }
    }

    val dir = androidx.compose.ui.platform.LocalLayoutDirection.current
    LazyVerticalGrid(
        GridCells.Adaptive(fit(112)), Modifier.fillMaxSize(),
        contentPadding = PaddingValues(padding.calculateLeftPadding(dir) + 16.dp, padding.calculateTopPadding(), padding.calculateRightPadding(dir) + 16.dp, padding.calculateBottomPadding()),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        val full: androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan(maxLineSpan) }
        item(span = full) { Title(here?.name ?: "Library", if (path.isEmpty()) null else ({ path.removeLastOrNull() })) }
        if (here == null) item(span = full) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Group { Field(typed, "Search your server", action = ImeAction.Search) }
                if (search.isEmpty()) Group { RowItem("Open a video from this phone", R.drawable.ic_folder_open, chevron = true, onClick = open) }
            }
        }
        val list = items
        when {
            problem != null -> item(span = full) {
                Column(Modifier.padding(top = 30.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) { Txt(problem!!, color = p.secondary); TextButton("Try again", { attempt++ }) }
            }
            list == null -> item(span = full) { Box(Modifier.fillMaxWidth().padding(40.dp), Alignment.Center) { Spinner() } }
            list.isEmpty() -> item(span = full) { Txt(if (search.isNotBlank()) "Nothing found." else "Nothing in here.", Modifier.padding(top = 20.dp), color = p.secondary) }
            else -> items(list, key = { it.id }, span = { if (it.type == "Episode") GridItemSpan(maxLineSpan) else GridItemSpan(1) }) { i ->
                val tap: () -> Unit = {
                    if (i.playable) context.startActivity(PlayerActivity.item(context, i.id))
                    else { typed.clearText(); path += i }
                }
                if (i.type == "Episode") Group { RowItem(listOfNotNull(i.number, i.name).joinToString(". "), detail = listOfNotNull(i.seriesName.takeIf { search.isNotEmpty() }, i.ticks?.let { "${it / 600_000_000} min" }, "Watched".takeIf { i.userData?.played == true }).joinToString(" · "), onClick = tap) }
                else Cover(i, tap)
            }
        }
    }
}

@Composable
private fun Cover(i: Item, onClick: () -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.press(onClick = onClick), Arrangement.spacedBy(6.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(if (i.type == "CollectionFolder" || i.type == "UserView") 16 / 9f else 2 / 3f).clip(RoundedCornerShape(10.dp)).background(p.card), Alignment.Center) {
            Icon(if (i.type == "Movie") R.drawable.ic_movie else R.drawable.ic_tv, size = 30.dp, color = p.secondary)
            App.client()?.poster(i)?.let { AsyncImage(it, i.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        }
        Txt(i.name, size = 12.sp, weight = 600, lines = 2)
        i.year?.let { Txt("$it", size = 11.sp, color = p.secondary) }
    }
}
