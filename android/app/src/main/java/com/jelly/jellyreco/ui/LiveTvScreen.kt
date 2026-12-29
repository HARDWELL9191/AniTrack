package com.jelly.jellyreco.ui

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jelly.jellyreco.App
import com.jelly.jellyreco.AppModel
import com.jelly.jellyreco.R
import com.jelly.jellyreco.admin.instant
import com.jelly.jellyreco.data.Item
import com.jelly.jellyreco.data.ServerProblem
import kotlinx.coroutines.launch
import java.util.Date

private class Channels {
    var all by mutableStateOf<List<Item>?>(null); var programs by mutableStateOf<Map<String?, List<Item>>>(emptyMap()); var failed by mutableStateOf(false)
    suspend fun load(m: AppModel) {
        val c = m.client ?: return
        // No answer isn't "no channels"; what's shown stays.
        try { all = c.channels() } catch (_: ServerProblem) { failed = true; return }
        failed = false; programs = try { c.programs(all.orEmpty().take(80).map { it.id }, 6).groupBy { it.channel } } catch (_: ServerProblem) { emptyMap() }
    }
}

/** Your channels, what's on and what's next. A tap plays. */
@Composable
fun LiveTvScreen() = Grouped { Frame("Live TV") { padding ->
    val m = App.model; val p = LocalPalette.current; val context = LocalContext.current; val s = LocalEntry.current.keep("channels") { Channels() }
    LaunchedEffect(Unit) { s.load(m) }
    Refreshable({ s.load(m) }, padding.calculateTopPadding()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = pageInsets(padding)) {
            val l = s.all; item { Spacer(Modifier.height(12.dp)) }
            if (l.isNullOrEmpty()) item { if (s.failed) Empty("Couldn't load the channels", R.drawable.ic_cloud_off, "Pull down to try again.") else if (l == null) Loading() else Empty("No channels", R.drawable.ic_tv) }
            else items(l, key = { it.id }) { ch -> val love = { m.scope.launch { m.toggleFavourite(ch) }; Unit }
                CardPart(ch === l.first(), ch === l.last()) { SwipeRow(Swipe("Favourite", R.drawable.ic_heart, p.pink, love)) { FormRow(onClick = { m.play(context, ch, 0.0) }) {
                    Picture(ch.images["Primary"]?.let { m.client?.image(ch.id, tag = it, width = 200) }, Modifier.size(fit(64), fit(40)), R.drawable.ic_tv, ContentScale.Fit)
                    Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                        Txt(listOfNotNull(ch.channelNumber, ch.name).joinToString(" · "), size = 15.sp, weight = 600); ch.program?.name?.let { Txt("Now: $it", size = 12.sp, color = p.secondary) }
                        s.programs[ch.id]?.getOrNull(1)?.let { n -> Txt("Next: ${n.name}${instant(n.starts)?.let { " · " + DateFormat.getTimeFormat(context).format(Date.from(it)) } ?: ""}", size = 11.sp, color = p.secondary) }
                    }
                    if (m.favourite(ch)) Icon(R.drawable.ic_heart_fill, size = 20.dp, color = p.pink, label = "Favourite")
                } } }
            }
        }
    }
} }
