package dev.local.smotor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Text
import coil.compose.AsyncImage

/**
 * For a row of cards: when the row itself ends up focused, hand the focus to
 * [card]. Moving onto a row with the remote can select the scrolling
 * container instead of anything in it (measured on the TV: the row reported
 * itself focused and no card did), which leaves nothing visibly selected.
 * While a card holds focus the row only "has" it, so this does not fight
 * moving between cards.
 */
internal fun Modifier.enterAtCard(card: FocusRequester): Modifier =
    onFocusChanged { if (it.isFocused) card.requestFocus() }

/** The frame every card shares: rounded, grows and gets a white outline when focused. */
@Composable
internal fun FocusCard(
    width: Dp,
    height: Dp,
    modifier: Modifier = Modifier,
    focusedScale: Float = 1.08f,
    onClick: () -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    Card(
        onClick = onClick,
        modifier = modifier.size(width, height),
        shape = CardDefaults.shape(CardShape),
        scale = CardDefaults.scale(focusedScale = focusedScale),
        border = CardDefaults.border(focusedBorder = FocusBorder),
        glow = CardDefaults.glow(focusedGlow = Glow(Color.White.copy(alpha = 0.28f), 14.dp)),
        colors = CardDefaults.colors(containerColor = Surface, focusedContainerColor = Surface),
    ) {
        Box(Modifier.fillMaxSize(), content = content)
    }
}

/** Dark placeholder for a card that has no artwork. */
@Composable
internal fun NoArtwork() {
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF2A2D36), Surface))))
}

/** A label in the corner of a card: "просмотрено", "ищу раздачу…". */
@Composable
internal fun CardTag(text: String, modifier: Modifier = Modifier) {
    Text(
        text, color = Color.White, fontSize = 11.sp,
        modifier = modifier.padding(6.dp).clip(Pill).background(Color.Black.copy(alpha = 0.65f)).padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

/** A film or series as a poster. */
@Composable
internal fun PosterCard(title: Title, modifier: Modifier = Modifier, onClick: () -> Unit) {
    FocusCard(112.dp, 168.dp, modifier, focusedScale = 1.1f, onClick = onClick) {
        Box(Modifier.fillMaxSize()) {
            val poster = title.meta?.posterUrl
            if (poster != null) {
                AsyncImage(model = poster, contentDescription = title.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                // No artwork: the name itself is the poster.
                NoArtwork()
                Text(
                    title.title, color = Color.White, fontSize = 14.sp, lineHeight = 18.sp,
                    fontWeight = FontWeight.Medium, maxLines = 6, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.BottomStart).padding(10.dp),
                )
            }
            when {
                !title.ready -> CardTag("ищу раздачу…", Modifier.align(Alignment.TopStart))
                Library.isWatched(title) -> CardTag("просмотрено", Modifier.align(Alignment.TopStart))
            }
        }
    }
}

/** An Internet Archive film that is not in the library yet. */
@Composable
internal fun ArchiveCard(found: Found, modifier: Modifier = Modifier, onClick: () -> Unit) {
    FocusCard(168.dp, 126.dp, modifier, onClick = onClick) {
        Box(Modifier.fillMaxSize()) {
            AsyncImage(model = found.imageUrl, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.3f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.88f))))
            Column(Modifier.align(Alignment.BottomStart).padding(10.dp)) {
                Text(found.title, color = Color.White, fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (found.year > 0) Text(found.year.toString(), color = Soft, fontSize = 12.sp)
            }
            if (found.added) CardTag("в библиотеке", Modifier.align(Alignment.TopStart))
        }
    }
}
