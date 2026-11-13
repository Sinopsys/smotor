package dev.local.smotor

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val SLIDE_MS = 12_000

/**
 * Artwork from the library, one title at a time, each drifting slowly so that
 * nothing sits still on the panel. Any key ends it (see MainActivity).
 */
@Composable
fun Screensaver() {
    val slides = remember { Library.titles.orEmpty().filter { it.meta?.backdropUrl != null }.shuffled() }
    if (slides.isEmpty()) return
    var index by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(SLIDE_MS.toLong())
            index = (index + 1) % slides.size
        }
    }
    val clock by produceState(initialValue = "") {
        val format = SimpleDateFormat("HH:mm", Locale.getDefault())
        while (true) {
            value = format.format(Date())
            delay(15_000)
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Crossfade(targetState = index, animationSpec = tween(1800), label = "slide") { current ->
            val title = slides[current]
            val drift = remember { Animatable(1f) }
            LaunchedEffect(Unit) { drift.animateTo(1.1f, tween(SLIDE_MS + 2000, easing = LinearEasing)) }
            Box(Modifier.fillMaxSize()) {
                AsyncImage(
                    model = title.meta?.backdropUrl, contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = drift.value; scaleY = drift.value },
                )
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.5f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.8f))))
                Column(Modifier.align(Alignment.BottomStart).padding(start = Edge, bottom = 40.dp)) {
                    Text(title.title, color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold)
                    val line = facts(title)
                    if (line.isNotEmpty()) Text(line, color = Soft, fontSize = 15.sp, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
        Text(
            clock, color = Color.White.copy(alpha = 0.9f), fontSize = 40.sp, fontWeight = FontWeight.Light,
            modifier = Modifier.align(Alignment.TopEnd).padding(end = Edge, top = 30.dp),
        )
    }
}
