package com.jelly.jellyreco.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.toColorInt
import coil3.compose.AsyncImage
import com.jelly.jellyreco.App
import com.jelly.jellyreco.R
import com.jelly.jellyreco.data.AniList
import com.jelly.jellyreco.data.Anime
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.coroutines.CancellationException

@Composable
fun ForYouScreen(padding: PaddingValues) {
    val p = LocalPalette.current
    var picks by remember { mutableStateOf(App.picks) }
    var problem by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var index by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        if (picks.isNotEmpty()) return@LaunchedEffect
        problem = null
        try {
            val found = AniList.popular()
            App.picks = found; picks = found
            if (found.isEmpty()) problem = "AniList found nothing."
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) { problem = e.message?.takeIf { "AniList" in it } ?: "Couldn't reach AniList. Are you online?" }
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding).padding(horizontal = 16.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally,
    ) {
        Title("For You")
        Note("First look at this page: popular anime from AniList. The match % is only an example until AniList sign-in is in the app, and buttons don't save anything yet.")
        val pick = picks.getOrNull(index % maxOf(1, picks.size))
        when {
            pick != null -> PickCard(pick, index % picks.size + 1) { index++ }
            problem != null -> {
                Txt(problem!!, Modifier.padding(top = 40.dp), color = p.secondary)
                TextButton("Try again", { attempt++ })
            }
            else -> Spinner(Modifier.padding(top = 60.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PickCard(anime: Anime, position: Int, onNext: () -> Unit) {
    val p = LocalPalette.current
    val context = LocalContext.current
    val color = remember(anime.id) { runCatching { Color(anime.coverImage?.color!!.toColorInt()) }.getOrDefault(p.accent) }
    var age by remember(anime.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(anime.id) { age = AniList.age(anime.id) }
    // An example until the app knows your lists.
    val match = 97 - position % 12
    val details: () -> Unit = { openLink(context, anime.siteUrl ?: "https://anilist.co/anime/${anime.id}") }

    val behind = rememberLayerBackdrop()
    Box(Modifier.widthIn(max = 560.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp))) {
        // The card's own surface, tinted by the show's cover colour: what the glass buttons bend.
        Box(Modifier.matchParentSize().layerBackdrop(behind).background(p.card).background(Brush.verticalGradient(listOf(color.copy(alpha = 0.34f), color.copy(alpha = 0.10f)))))
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(14.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(Modifier.size(fit(120), fit(180)).press(onClick = details).clip(RoundedCornerShape(12.dp)).background(color.copy(alpha = 0.25f))) {
                    AsyncImage(anime.coverImage?.extraLarge, anime.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    age?.let { AgeBubble(it, Modifier.align(Alignment.TopStart).padding(6.dp)) }
                    MatchBubble(match, Modifier.align(Alignment.BottomStart).padding(6.dp))
                }
                Column(Modifier.weight(1f), Arrangement.spacedBy(8.dp)) {
                    Txt("Pick $position", size = 12.sp, color = p.secondary)
                    SelectionContainer { Txt(anime.name, size = 20.sp, weight = 700, lines = 3) }
                    Txt("$match% match", size = 17.sp, weight = 600, color = p.pink)
                    Txt(anime.facts, size = 12.sp, color = p.secondary)
                    anime.averageScore?.let { s ->
                        val c = if (s >= 75) p.green else if (s >= 60) p.orange else p.red
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(R.drawable.ic_star, size = 15.dp, color = c)
                            Txt("%.1f/10".format(java.util.Locale.ROOT, s / 10.0), size = 12.sp, weight = 600, color = c)
                        }
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                anime.highlights.forEach { Txt(it, Modifier.background(p.accent.copy(alpha = 0.15f), RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 5.dp), 12.sp, 500, p.accent, 1) }
            }
            SelectionContainer { Txt(anime.synopsis, size = 15.sp, color = p.secondary, lines = 6) }
            CompositionLocalProvider(LocalBackdrop provides if (liveGlass()) behind else null) {
                ButtonGrid(
                    listOf(
                        GridButton("Plan to watch", R.drawable.ic_bookmark, kind = ButtonKind.Accent, onClick = onNext),
                        GridButton("Details", R.drawable.ic_info, onClick = details),
                        GridButton("Not for me", R.drawable.ic_thumb_down, p.red, onClick = onNext),
                        GridButton("Watched", R.drawable.ic_visibility, onClick = onNext),
                        GridButton("More like this", R.drawable.ic_stacks, onClick = { openLink(context, "https://anilist.co/anime/${anime.id}/x/recommendations") }),
                        GridButton("Another pick", R.drawable.ic_shuffle, onClick = onNext),
                    ),
                    Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
