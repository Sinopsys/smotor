package dev.local.smotor

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Text
import coil.compose.AsyncImage

// One palette and one set of measures for every screen.
internal val Background = Color(0xFF0B0C0F)
internal val Surface = Color(0xFF1B1D23)
internal val Accent = Color(0xFFF5B83D)
internal val Soft = Color.White.copy(alpha = 0.72f)
internal val Dim = Color.White.copy(alpha = 0.5f)
internal val Hairline = Color.White.copy(alpha = 0.3f)
internal val OnFocus = Color(0xFF111111)

/** Distance from the screen edge that content keeps; TVs crop a little. */
internal val Edge = 48.dp
internal val CardShape = RoundedCornerShape(10.dp)
internal val Pill = RoundedCornerShape(50)

/** A focused card or tile: white outline, slight growth. */
internal val FocusBorder = Border(androidx.compose.foundation.BorderStroke(2.dp, Color.White), shape = CardShape)

/** Full-screen artwork of the current title, darkened where text sits on it. */
@Composable
internal fun Backdrop(url: String?, dimmed: Boolean = false) {
    Crossfade(targetState = url, animationSpec = tween(700), label = "backdrop") { current ->
        if (current != null) {
            AsyncImage(
                model = current, contentDescription = null,
                contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(Modifier.fillMaxSize().background(Background))
        }
    }
    Box(
        Modifier.fillMaxSize().background(
            Brush.horizontalGradient(0f to Background.copy(alpha = 0.94f), 0.45f to Background.copy(alpha = 0.6f), 1f to Background.copy(alpha = if (dimmed) 0.45f else 0f))
        )
    )
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(0f to Background.copy(alpha = 0.55f), 0.25f to Color.Transparent, 0.5f to Background.copy(alpha = 0.4f), 1f to Background)
        )
    )
}

/** A small outlined label: a rating ("IMDb 7.4") or a fact about the file ("1080p"). */
@Composable
internal fun Badge(value: String, label: String = "") {
    Row(
        Modifier.border(1.dp, Hairline, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (label.isNotEmpty()) {
            Text(label, color = Dim, fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(end = 5.dp))
        }
        Text(value, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
internal fun RatingBadges(meta: Meta?) {
    if (meta == null) return
    if (meta.imdbRating > 0) Badge("%.1f".format(meta.imdbRating), "IMDb")
    if (meta.rottenTomatoes > 0) Badge("${meta.rottenTomatoes}%", "RT")
    if (meta.rating > 0) Badge("%.1f".format(meta.rating), "TMDB")
}

/** The one button style: translucent at rest, white when focused. [compact] is for toolbars. */
@Composable
internal fun ActionButton(
    text: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    compact: Boolean = false,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = modifier.height(if (compact) 34.dp else 46.dp),
        shape = ButtonDefaults.shape(Pill),
        scale = ButtonDefaults.scale(focusedScale = 1.05f),
        colors = ButtonDefaults.colors(
            containerColor = if (primary) Color.White.copy(alpha = 0.26f) else Color.White.copy(alpha = 0.14f),
            contentColor = Color.White,
            focusedContainerColor = Color.White, focusedContentColor = OnFocus,
        ),
        contentPadding = PaddingValues(horizontal = if (compact) 16.dp else 24.dp),
    ) {
        Text(text, fontSize = if (compact) 14.sp else 16.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/** How far into a file the viewer got, drawn along the bottom of its card. */
@Composable
internal fun ProgressLine(fraction: Float, modifier: Modifier = Modifier, height: Dp = 3.dp) {
    Box(modifier.fillMaxWidth().height(height).background(Color.White.copy(alpha = 0.25f))) {
        Box(Modifier.fillMaxWidth(fraction).height(height).clip(RoundedCornerShape(topEnd = 2.dp, bottomEnd = 2.dp)).background(Accent))
    }
}
