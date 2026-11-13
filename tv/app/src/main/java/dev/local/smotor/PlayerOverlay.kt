// Copyright (c) 2026 sinopsys. Original project: smotor, https://github.com/Sinopsys/smotor
// Licensed under the GNU AGPL v3; see LICENSE, NOTICE and TRADEMARK.md.

package dev.local.smotor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

private val EdgePadding = 48.dp

private const val SHOW_MS = 260
private const val HIDE_MS = 420

@Composable
fun PlayerOverlay(c: PlayerController, title: String) {
    Box(Modifier.fillMaxSize()) {
        // Soft dark gradients so text stays readable over bright frames.
        AnimatedVisibility(
            visible = c.controlsVisible,
            enter = fadeIn(tween(SHOW_MS)),
            exit = fadeOut(tween(HIDE_MS)),
        ) {
            Box(Modifier.fillMaxSize()) {
                Box(
                    Modifier.fillMaxWidth().height(150.dp).align(Alignment.TopCenter)
                        .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent)))
                )
                Box(
                    Modifier.fillMaxWidth().height(230.dp).align(Alignment.BottomCenter)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.82f))))
                )
            }
        }

        AnimatedVisibility(
            visible = c.controlsVisible,
            modifier = Modifier.align(Alignment.TopCenter),
            enter = fadeIn(tween(SHOW_MS)) + slideInVertically(tween(SHOW_MS)) { -it / 3 },
            exit = fadeOut(tween(HIDE_MS)) + slideOutVertically(tween(HIDE_MS)) { -it / 3 },
        ) {
            TopBar(title, c.positionMs, c.durationMs)
        }

        AnimatedVisibility(
            visible = c.controlsVisible,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = fadeIn(tween(SHOW_MS)) + slideInVertically(tween(SHOW_MS)) { it / 3 },
            exit = fadeOut(tween(HIDE_MS)) + slideOutVertically(tween(HIDE_MS)) { it / 3 },
        ) {
            BottomControls(c)
        }

        // Seeking with the controls hidden still shows where you are, but only a thin line.
        AnimatedVisibility(
            visible = !c.controlsVisible && c.seekFlash != null,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = fadeIn(tween(160)),
            exit = fadeOut(tween(HIDE_MS)),
        ) {
            Box(
                Modifier.fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f))))
                    .padding(start = EdgePadding, end = EdgePadding, top = 60.dp, bottom = 34.dp)
            ) {
                TimelineRow(c, focused = false)
            }
        }

        SeekIndicator(c.seekFlash, forward = false, Modifier.align(Alignment.CenterStart).padding(start = 90.dp))
        SeekIndicator(c.seekFlash, forward = true, Modifier.align(Alignment.CenterEnd).padding(end = 90.dp))

        if (!c.controlsVisible) PlayPausePop(c.playFlash, Modifier.align(Alignment.Center))

        AnimatedVisibility(
            visible = c.buffering && c.problem == null,
            modifier = Modifier.align(Alignment.Center),
            enter = fadeIn(tween(300, delayMillis = 350)),
            exit = fadeOut(tween(200)),
        ) {
            Buffering(c.bufferingInfo)
        }

        AnimatedVisibility(
            visible = c.notice != null,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 34.dp),
            enter = fadeIn(tween(SHOW_MS)),
            exit = fadeOut(tween(HIDE_MS)),
        ) {
            var last by remember { mutableStateOf("") }
            c.notice?.let { last = it }
            Text(
                last, color = Color.White, fontSize = 16.sp,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.6f))
                    .padding(horizontal = 20.dp, vertical = 9.dp),
            )
        }

        AnimatedVisibility(
            visible = c.noSeeds && c.problem == null,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 120.dp),
            enter = fadeIn(tween(SHOW_MS)),
            exit = fadeOut(tween(HIDE_MS)),
        ) {
            Message("У раздачи сейчас нет сидов", "Жду, пока появится источник. Назад — выйти.")
        }

        c.problem?.let { problem ->
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)), contentAlignment = Alignment.Center) {
                Message(
                    problem.title,
                    problem.detail + "\n" + if (problem.retry) "OK — попробовать ещё раз · Назад — выйти" else "Назад — выйти",
                )
            }
        }

        AnimatedVisibility(
            visible = c.statsVisible,
            modifier = Modifier.align(Alignment.TopStart).padding(start = EdgePadding, top = 84.dp),
            enter = fadeIn(tween(SHOW_MS)),
            exit = fadeOut(tween(HIDE_MS)),
        ) {
            StatsPanel(c.stats)
        }

        AnimatedVisibility(
            visible = c.panel != null,
            modifier = Modifier.align(Alignment.CenterEnd),
            enter = fadeIn(tween(SHOW_MS)) + slideInHorizontally(tween(SHOW_MS)) { it / 3 },
            exit = fadeOut(tween(SHOW_MS)) + slideOutHorizontally(tween(SHOW_MS)) { it / 3 },
        ) {
            TrackPanel(c)
        }
    }
}

/** A titled message box for things the viewer has to know about. */
@Composable
private fun Message(title: String, detail: String) {
    Column(
        Modifier.width(520.dp).clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(alpha = 0.82f))
            .padding(horizontal = 28.dp, vertical = 22.dp),
    ) {
        Text(title, color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
        Text(detail, color = Soft, fontSize = 15.sp, lineHeight = 22.sp, modifier = Modifier.padding(top = 8.dp))
    }
}

/** Figures about the stream, for the curious. */
@Composable
private fun StatsPanel(stats: List<Pair<String, String>>) {
    Column(
        Modifier.clip(RoundedCornerShape(12.dp)).background(Color.Black.copy(alpha = 0.72f))
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        stats.forEach { (name, value) ->
            Row {
                Text(name, color = Soft, fontSize = 13.sp, modifier = Modifier.width(150.dp))
                Text(value, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun TopBar(title: String, positionMs: Long, durationMs: Long) {
    Row(
        Modifier.fillMaxWidth().padding(start = EdgePadding, end = EdgePadding, top = 30.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        if (durationMs > 0) {
            val endsAt = remember(positionMs / 30_000, durationMs) {
                SimpleDateFormat("HH:mm", Locale.getDefault())
                    .format(Date(System.currentTimeMillis() + durationMs - positionMs))
            }
            Text("закончится в $endsAt", color = Soft, fontSize = 15.sp, modifier = Modifier.padding(start = 24.dp))
        }
    }
}

@Composable
private fun BottomControls(c: PlayerController) {
    Column(Modifier.fillMaxWidth().padding(start = EdgePadding, end = EdgePadding, bottom = 30.dp)) {
        TimelineRow(c, focused = c.zone == Zone.Main)
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            c.buttons.forEachIndexed { index, button ->
                val focused = c.zone == Zone.Buttons && c.buttonIndex == index
                if (button == ControlButton.Play) PlayButton(c.playing, focused) else PillButton(button.label, focused)
            }
        }
    }
}

@Composable
private fun TimelineRow(c: PlayerController, focused: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(formatTime(c.positionMs), color = Color.White, fontSize = 15.sp)
        Timeline(
            c.positionMs, c.bufferedMs, c.durationMs, focused,
            Modifier.weight(1f).padding(horizontal = 16.dp),
        )
        Text("−" + formatTime(c.durationMs - c.positionMs), color = Soft, fontSize = 15.sp)
    }
}

@Composable
private fun Timeline(positionMs: Long, bufferedMs: Long, durationMs: Long, focused: Boolean, modifier: Modifier) {
    fun fraction(ms: Long) = if (durationMs > 0) (ms.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val progress by animateFloatAsState(fraction(positionMs), tween(220, easing = LinearEasing), label = "progress")
    val buffered = fraction(bufferedMs)
    val thickness by animateDpAsState(if (focused) 6.dp else 3.dp, label = "thickness")
    val thumb by animateDpAsState(if (focused) 8.dp else 0.dp, label = "thumb")

    Canvas(modifier.height(20.dp)) {
        val y = size.height / 2
        val stroke = thickness.toPx()
        fun line(color: Color, to: Float) =
            drawLine(color, Offset(0f, y), Offset(size.width * to, y), stroke, StrokeCap.Round)
        line(Color.White.copy(alpha = 0.22f), 1f)
        if (buffered > 0f) line(Color.White.copy(alpha = 0.42f), buffered)
        if (progress > 0f) line(Accent, progress)
        if (thumb.toPx() > 0f) drawCircle(Color.White, thumb.toPx(), Offset(size.width * progress, y))
    }
}

@Composable
private fun PlayButton(playing: Boolean, focused: Boolean) {
    val scale by animateFloatAsState(if (focused) 1.1f else 1f, label = "scale")
    val background by animateColorAsState(if (focused) Color.White else Color.White.copy(alpha = 0.16f), label = "bg")
    val foreground by animateColorAsState(if (focused) Color(0xFF111111) else Color.White, label = "fg")
    Box(
        Modifier.graphicsLayer { scaleX = scale; scaleY = scale }.size(54.dp).clip(CircleShape).background(background),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(22.dp)) { if (playing) pauseIcon(foreground) else playIcon(foreground) }
    }
}

@Composable
private fun PillButton(label: String, focused: Boolean) {
    val scale by animateFloatAsState(if (focused) 1.06f else 1f, label = "scale")
    val background by animateColorAsState(if (focused) Color.White else Color.White.copy(alpha = 0.16f), label = "bg")
    val foreground by animateColorAsState(if (focused) Color(0xFF111111) else Color.White, label = "fg")
    Box(
        Modifier.graphicsLayer { scaleX = scale; scaleY = scale }.height(46.dp).clip(RoundedCornerShape(50))
            .background(background).padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = foreground, fontSize = 16.sp, fontWeight = FontWeight.Medium)
    }
}

/** "10 секунд" with three chevrons running in the seek direction. */
@Composable
private fun SeekIndicator(flash: SeekFlash?, forward: Boolean, modifier: Modifier) {
    var seconds by remember { mutableStateOf(10) }
    if (flash != null && flash.forward == forward) seconds = flash.seconds

    AnimatedVisibility(
        visible = flash != null && flash.forward == forward,
        modifier = modifier,
        enter = fadeIn(tween(120)) + scaleIn(tween(180), initialScale = 0.8f),
        exit = fadeOut(tween(350)),
    ) {
        val wave by rememberInfiniteTransition(label = "seek").animateFloat(
            initialValue = 0f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(650, easing = LinearEasing), RepeatMode.Restart),
            label = "wave",
        )
        Box(
            Modifier.size(170.dp)
                .background(Brush.radialGradient(listOf(Color.Black.copy(alpha = 0.6f), Color.Transparent))),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Canvas(Modifier.size(width = 66.dp, height = 26.dp)) {
                    val step = size.width / 3
                    for (i in 0 until 3) {
                        // The lit chevron travels in the direction of the seek.
                        val order = if (forward) i else 2 - i
                        val distance = abs(wave * 3f - order - 0.5f)
                        val alpha = (1f - distance / 1.5f).coerceIn(0.25f, 1f)
                        chevron(Color.White.copy(alpha = alpha), forward, Offset(step * i + step / 2, size.height / 2), size.height / 2)
                    }
                }
                Text(
                    seekLabel(seconds), color = Color.White, fontSize = 16.sp,
                    fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

/** Brief play/pause mark in the centre when the state changes with the controls hidden. */
@Composable
private fun PlayPausePop(flash: PlayFlash?, modifier: Modifier) {
    val progress = remember { Animatable(1f) }
    LaunchedEffect(flash?.token) {
        if (flash != null) {
            progress.snapTo(0f)
            progress.animateTo(1f, tween(520))
        }
    }
    val p = progress.value
    if (flash == null || p >= 1f) return
    Box(
        modifier.graphicsLayer {
            alpha = 1f - p
            scaleX = 0.85f + 0.45f * p
            scaleY = 0.85f + 0.45f * p
        }.size(96.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(34.dp)) { if (flash.playing) playIcon(Color.White) else pauseIcon(Color.White) }
    }
}

@Composable
private fun Buffering(info: String?) {
    val angle by rememberInfiniteTransition(label = "spin").animateFloat(
        initialValue = 0f, targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing)),
        label = "angle",
    )
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(Modifier.size(52.dp)) {
            val stroke = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
            drawArc(Color.White.copy(alpha = 0.2f), 0f, 360f, false, style = stroke)
            drawArc(Color.White, angle, 90f, false, style = stroke)
        }
        var last by remember { mutableStateOf<String?>(null) }
        if (info != null) last = info
        last?.let { Text(it, color = Soft, fontSize = 14.sp, modifier = Modifier.padding(top = 12.dp)) }
    }
}

@Composable
private fun TrackPanel(c: PlayerController) {
    var title by remember { mutableStateOf("") }
    c.panel?.let { title = it.title }
    val listState = rememberLazyListState()
    LaunchedEffect(c.panelIndex) {
        delay(10)
        listState.animateScrollToItem((c.panelIndex - 2).coerceAtLeast(0))
    }
    Box(
        Modifier.fillMaxHeight().width(420.dp)
            .background(Brush.horizontalGradient(0f to Color.Transparent, 0.24f to Color.Black.copy(alpha = 0.93f), 1f to Color.Black.copy(alpha = 0.97f)))
            .padding(start = 110.dp, end = EdgePadding, top = 44.dp)
    ) {
        Column {
            Text(title, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(18.dp))
            LazyColumn(
                state = listState,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(bottom = 30.dp),
            ) {
                itemsIndexed(c.panelOptions) { index, option ->
                    val focused = index == c.panelIndex
                    val background by animateColorAsState(if (focused) Color.White else Color.Transparent, label = "bg")
                    val foreground by animateColorAsState(if (focused) Color(0xFF111111) else Color.White, label = "fg")
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(background)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(8.dp).clip(CircleShape)
                                .background(if (option.selected) Accent else Color.Transparent)
                        )
                        Text(
                            option.label, color = foreground, fontSize = 17.sp, maxLines = 2,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 12.dp),
                        )
                    }
                }
            }
        }
    }
}

/** "10 секунд", then "1 мин 30 с", "20 мин" once the jump is a minute or more. */
private fun seekLabel(seconds: Int): String {
    if (seconds < 60) return "$seconds ${secondsWord(seconds)}"
    val minutes = seconds / 60
    val rest = seconds % 60
    return if (rest == 0) "$minutes мин" else "$minutes мин $rest с"
}

private fun secondsWord(n: Int): String {
    val lastTwo = n % 100
    val last = n % 10
    return when {
        lastTwo in 11..14 -> "секунд"
        last == 1 -> "секунда"
        last in 2..4 -> "секунды"
        else -> "секунд"
    }
}

private fun DrawScope.playIcon(color: Color) {
    val path = Path().apply {
        moveTo(size.width * 0.2f, size.height * 0.08f)
        lineTo(size.width * 0.92f, size.height * 0.5f)
        lineTo(size.width * 0.2f, size.height * 0.92f)
        close()
    }
    drawPath(path, color)
}

private fun DrawScope.pauseIcon(color: Color) {
    val bar = Size(size.width * 0.26f, size.height * 0.84f)
    val top = size.height * 0.08f
    drawRect(color, Offset(size.width * 0.14f, top), bar)
    drawRect(color, Offset(size.width * 0.60f, top), bar)
}

private fun DrawScope.chevron(color: Color, forward: Boolean, center: Offset, half: Float) {
    val dx = half * 0.5f * if (forward) 1 else -1
    val path = Path().apply {
        moveTo(center.x - dx, center.y - half * 0.8f)
        lineTo(center.x + dx, center.y)
        lineTo(center.x - dx, center.y + half * 0.8f)
    }
    drawPath(path, color, style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
}
