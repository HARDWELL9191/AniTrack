package com.jelly.jellyreco

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jelly.jellyreco.ui.ForYouScreen
import com.jelly.jellyreco.ui.Icon
import com.jelly.jellyreco.ui.JellyTheme
import com.jelly.jellyreco.ui.LibraryScreen
import com.jelly.jellyreco.ui.LocalBackdrop
import com.jelly.jellyreco.ui.LocalPalette
import com.jelly.jellyreco.ui.SettingsScreen
import com.jelly.jellyreco.ui.Txt
import com.jelly.jellyreco.ui.glass
import com.jelly.jellyreco.ui.liveGlass
import com.jelly.jellyreco.ui.press
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { JellyTheme(isSystemInDarkTheme()) { Tabs(intent.getIntExtra("tab", 0)) } }
    }
}

@Composable
private fun Tabs(first: Int) {
    val p = LocalPalette.current
    var tab by rememberSaveable { mutableIntStateOf(first) }
    val holder = rememberSaveableStateHolder()
    val page = rememberLayerBackdrop(onDraw = { drawRect(p.page); drawContent() })
    val safe = WindowInsets.safeDrawing.asPaddingValues()
    val dir = LocalLayoutDirection.current
    val padding = PaddingValues(safe.calculateStartPadding(dir), safe.calculateTopPadding(), safe.calculateEndPadding(dir), safe.calculateBottomPadding() + 96.dp)
    Box(Modifier.fillMaxSize().background(p.page)) {
        Box(Modifier.fillMaxSize().layerBackdrop(page)) {
            holder.SaveableStateProvider(tab) {
                when (tab) { 0 -> LibraryScreen(padding); 1 -> ForYouScreen(padding); else -> SettingsScreen(padding) }
            }
        }
        CompositionLocalProvider(LocalBackdrop provides if (liveGlass()) page else null) {
            Row(
                Modifier.align(Alignment.BottomCenter).padding(bottom = safe.calculateBottomPadding() + 12.dp, start = 24.dp, end = 24.dp)
                    .widthIn(max = 420.dp).fillMaxWidth().height(64.dp).glass().padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                listOf("Library" to R.drawable.ic_video_library, "For You" to R.drawable.ic_recommend, "Settings" to R.drawable.ic_settings).forEachIndexed { i, (name, icon) ->
                    val color = if (i == tab) p.accent else p.text
                    Column(
                        Modifier.weight(1f).press { tab = i }.semantics { selected = i == tab }.padding(vertical = 8.dp),
                        Arrangement.spacedBy(2.dp), Alignment.CenterHorizontally,
                    ) { Icon(icon, size = 24.dp, color = color); Txt(name, size = 11.sp, weight = 600, color = color, lines = 1) }
                }
            }
        }
    }
}
