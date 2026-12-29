package com.jelly.jellyreco.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jelly.jellyreco.App
import com.jelly.jellyreco.R
import com.jelly.jellyreco.data.Jellyfin
import com.jelly.jellyreco.data.ServerInfo
import com.jelly.jellyreco.data.ServerProblem
import com.jelly.jellyreco.data.User
import com.jelly.jellyreco.player.PlayerActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Opens a video from the phone. */
@Composable
fun rememberFileOpener(backup: Boolean = false): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? -> uri?.let { context.startActivity(PlayerActivity.file(context, it, backup)) } }
    // Some phones don't know .mkv as a video.
    return { launcher.launch(arrayOf("video/*", "application/x-matroska", "application/octet-stream")) }
}

@Composable
fun SignInFlow() {
    val m = App.model
    var server by rememberState<Pair<Jellyfin, ServerInfo>?>(null)
    if (m.client != null || server != null) BackHandler { if (server != null) server = null else m.signingIn = false }
    server?.let { (c, info) -> PickUser(c, info) { server = null } } ?: PickServer { c, info -> server = c to info }
}

@Composable
private fun PickServer(found: (Jellyfin, ServerInfo) -> Unit) {
    val m = App.model; val p = LocalPalette.current; val context = LocalContext.current; val scope = rememberCoroutineScope()
    val address = rememberTextFieldState(); var busy by rememberState(false); var problem by rememberState<String?>(null)
    fun connect() { scope.launch {
        busy = true; problem = null
        try { val (c, info) = Jellyfin.find(m.store.device, address.text.toString()); found(c, info) } catch (e: ServerProblem) { problem = e.message } finally { busy = false }
    } }
    // Android 17 asks before apps may reach servers at home. Whatever the answer, connecting is tried.
    val network = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { connect() }
    val go = {
        if (!busy && Jellyfin.addresses(address.text.toString()).isNotEmpty()) {
            if (Build.VERSION.SDK_INT >= 37 && context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED) network.launch(Manifest.permission.ACCESS_LOCAL_NETWORK) else connect()
        }
    }
    val s = safe()
    Box(Modifier.fillMaxSize().background(p.page).background(Brush.linearGradient(listOf(Color(0xFF8E3EA8).copy(alpha = 0.45f), Color(0xFF0083B0).copy(alpha = 0.30f), p.page))), Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 520.dp).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(s).padding(horizontal = 24.dp), Arrangement.spacedBy(28.dp)) {
            Column(Modifier.fillMaxWidth().padding(top = 48.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
                Box(Modifier.size(112.dp).clip(RoundedCornerShape(25.dp))) {
                    Image(painterResource(R.drawable.ic_app_background), null, Modifier.fillMaxSize()); Image(painterResource(R.drawable.ic_app_foreground), "JellyReco", Modifier.fillMaxSize())
                }
                Txt("JellyReco", size = 34.sp, weight = 700)
                Txt("Your Jellyfin library, every format, with picks made for you.", color = p.secondary, align = TextAlign.Center)
            }
            val saved = m.store.saved.servers.filter { it.users.isNotEmpty() }
            if (saved.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Txt("Signed-in accounts", weight = 600)
                saved.forEach { v -> v.users.forEach { u ->
                    Row(Modifier.fillMaxWidth().press { m.switchTo(v, u) }.background(p.card.copy(alpha = 0.7f), RoundedCornerShape(16.dp)).padding(12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                        Face(u.image?.let { v.urls.first().trimEnd('/') + "/Users/${u.id}/Images/Primary?maxWidth=200&tag=$it" }, 40.dp)
                        Column(Modifier.weight(1f)) { Txt(u.name, weight = 600); Txt(v.name, size = 12.sp, color = p.secondary) }
                        Icon(R.drawable.ic_chevron_right, size = 20.dp, color = p.secondary)
                    }
                } }
            }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Txt("Server address", weight = 600)
                Box(Modifier.background(p.card.copy(alpha = 0.8f), RoundedCornerShape(14.dp))) { Field(address, "e.g. 192.168.1.20:8096 or jellyfin.example.com", type = KeyboardType.Uri, action = ImeAction.Go, onDone = go) }
                problem?.let { Txt(it, size = 13.sp, color = p.red) }
            }
            GlassButton(go, Modifier.fillMaxWidth(), ButtonKind.Accent, !busy && address.text.isNotBlank()) {
                if (busy) Spinner(size = 22.dp, color = Color.White) else Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { Icon(R.drawable.ic_dns, color = Color.White); Txt("Connect", weight = 600, color = Color.White) }
            }
        }
    }
}

@Composable
private fun PickUser(c: Jellyfin, info: ServerInfo, back: () -> Unit) {
    val m = App.model; val p = LocalPalette.current; val scope = rememberCoroutineScope(); val s = safe()
    var users by rememberState<List<User>>(emptyList()); var quick by rememberState(false); var quickOpen by rememberState(false)
    val name = rememberTextFieldState(); val password = remember { TextFieldState() }   // not kept when the system restarts the app
    val focus = remember { FocusRequester() }
    var busy by rememberState(false); var problem by rememberState<String?>(null)
    LaunchedEffect(c) { try { users = c.publicUsers() } catch (_: ServerProblem) {}; quick = c.quickConnectOn() }
    fun signIn() {
        if (busy || name.text.isBlank()) return
        busy = true; problem = null
        scope.launch {
            try { m.signedIn(c, info, c.signIn(name.text.toString(), password.text.toString())) } catch (e: ServerProblem) { problem = if (e.code == 401) "Wrong username or password." else e.message } finally { busy = false }
        }
    }
    Box(Modifier.fillMaxSize().background(p.page), Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(s).padding(horizontal = 16.dp), Arrangement.spacedBy(18.dp)) {
            Title(info.name ?: "Sign in", back)
            Group { RowItem("Server", detail = info.name ?: c.server.host); info.version?.let { RowItem("Version", detail = it) } }
            if (users.isNotEmpty()) Group("Who's watching?") {
                LazyRow(contentPadding = PaddingValues(14.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    items(users, key = { it.id }) { u ->
                        Column(Modifier.width(76.dp).press { name.setTextAndPlaceCursorAtEnd(u.name); password.clearText(); if (u.hasPassword == false) signIn() else focus.requestFocus() }, Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally) {
                            Face(u.image?.let { c.userImage(u.id, it) }, 64.dp); Txt(u.name, size = 12.sp, lines = 1)
                        }
                    }
                }
            }
            Group("Sign in") {
                Field(name, "Username"); Box(Modifier.fillMaxWidth().height(0.5.dp).background(p.line))
                Box(Modifier.focusRequester(focus)) { Field(password, "Password", secret = true, action = ImeAction.Go, onDone = ::signIn) }
            }
            problem?.let { Txt(it, Modifier.padding(horizontal = 14.dp), 13.sp, color = p.red) }
            TextButton(if (busy) "Signing in…" else "Sign in", ::signIn, Modifier.fillMaxWidth(), ButtonKind.Accent, !busy && name.text.isNotBlank())
            if (quick) Group(footer = "Get a code here, then approve it from the Jellyfin web dashboard or another app where you're signed in.") { RowItem("Use Quick Connect", R.drawable.ic_qr_code, onClick = { quickOpen = true }) }
        }
        Sheet("Quick Connect", quickOpen, { quickOpen = false }) { padding -> QuickConnectCode(padding, c, info) }
    }
}

@Composable
private fun QuickConnectCode(padding: PaddingValues, c: Jellyfin, info: ServerInfo) {
    val m = App.model; val p = LocalPalette.current
    var code by rememberState<String?>(null); var problem by rememberState<String?>(null)
    LaunchedEffect(Unit) {
        try {
            val start = c.quickConnectStart(); val secret = start.secret ?: throw ServerProblem("Quick Connect didn't start.")
            code = start.code
            repeat(120) {   // about 10 minutes
                delay(5_000)
                // The network failed for a moment: keep asking.
                val state = try { c.quickConnectState(secret) } catch (e: ServerProblem) { if (e.noAnswer) null else throw e }
                if (state?.done == true) { m.signedIn(c, info, c.quickConnectSignIn(secret)); return@LaunchedEffect }
            }
            code = null; problem = "The code expired. Try again."
        } catch (e: ServerProblem) { code = null; problem = e.message }
    }
    Column(Modifier.fillMaxSize().padding(padding).padding(28.dp), Arrangement.spacedBy(20.dp), Alignment.CenterHorizontally) {
        if (code != null) {
            SelectionContainer { Txt(code!!, Modifier.background(p.accent.copy(alpha = 0.2f), RoundedCornerShape(18.dp)).padding(horizontal = 24.dp, vertical = 12.dp), 44.sp, 700, tabular = true) }
            Txt("Enter this code in Jellyfin under Profile → Quick Connect on a device where you're signed in.", size = 15.sp, color = p.secondary, align = TextAlign.Center); Spinner()
        } else if (problem != null) Txt(problem!!, color = p.red) else Spinner()
    }
}
