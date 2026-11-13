package dev.local.smotor

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One card on the home screen. */
private sealed interface Tile {
    val key: String
    val title: Title

    /** A film or a series; opens its screen. */
    data class Poster(val row: String, override val title: Title) : Tile {
        override val key get() = "$row/${title.id}"
    }

    /** A file the viewer stopped in; resumes it. */
    data class Continue(
        override val title: Title,
        val season: Season?,
        val episode: Episode?,
        val source: Source,
        val progress: Progress,
    ) : Tile {
        override val key get() = "continue/${title.id}"
    }
}

private data class Shelf(val name: String, val tiles: List<Tile>)

private const val NEW_FOR_SECONDS = 7 * 24 * 3600L

private fun shelves(titles: List<Title>, watch: WatchStore): List<Shelf> = buildList {
    val playable = titles.filter { it.playable }

    val resumable = playable.mapNotNull { latestUnfinished(it, watch) }.sortedByDescending { it.progress.watchedAt }
    if (resumable.isNotEmpty()) add(Shelf("Продолжить просмотр", resumable))

    val now = System.currentTimeMillis() / 1000
    val recent = playable.filter { now - it.addedAt < NEW_FOR_SECONDS }.sortedByDescending { it.addedAt }
    // With a small library "recent" would just repeat the shelves below it.
    if (recent.isNotEmpty() && recent.size < playable.size) add(Shelf("Недавно добавленные", recent.map { Tile.Poster("new", it) }))

    val series = playable.filter { it.isSeries }
    val films = playable.filter { !it.isSeries }
    if (series.isNotEmpty()) add(Shelf("Сериалы", series.map { Tile.Poster("series", it) }))
    if (films.isNotEmpty()) add(Shelf("Фильмы", films.map { Tile.Poster("films", it) }))

    val pending = titles.filter { !it.playable }
    if (pending.isNotEmpty()) add(Shelf("Добавляются", pending.map { Tile.Poster("pending", it) }))
}

/** The file of a title the viewer most recently left unfinished, if any. */
private fun latestUnfinished(title: Title, watch: WatchStore): Tile.Continue? {
    val candidates = buildList {
        title.sources.forEach { add(Triple(null as Season?, null as Episode?, it)) }
        title.seasons.forEach { s -> s.episodes.forEach { e -> e.sources.forEach { add(Triple(s, e, it)) } } }
    }
    return candidates.mapNotNull { (season, episode, source) ->
        watch.progress(source.key)?.takeIf { it.resumable }?.let { Tile.Continue(title, season, episode, source, it) }
    }.maxByOrNull { it.progress.watchedAt }
}

@Composable
fun HomeScreen(
    titles: List<Title>?,
    announcement: String,
    error: String?,
    watch: WatchStore,
    resumeTick: Int,
    focusKey: String?,
    onFocus: (String) -> Unit,
    onOpen: (Title) -> Unit,
    onPlay: (PlayRequest) -> Unit,
) {
    val rows = remember(titles, resumeTick) { titles?.let { shelves(it, watch) } }
    val allTiles = rows.orEmpty().flatMap { it.tiles }
    val focused = allTiles.firstOrNull { it.key == focusKey } ?: allTiles.firstOrNull()

    Box(Modifier.fillMaxSize()) {
        Backdrop(focused?.title?.meta?.backdropUrl)
        Column(Modifier.fillMaxSize()) {
            TopBar(error)
            Announcement(announcement)
            when {
                rows == null -> if (error == null) LoadingShelves() else Notice("")
                rows.isEmpty() -> Notice("Пока пусто.\nОткрой ${Api.baseUrl} на телефоне или компьютере и добавь магнет-ссылку или .torrent-файл.")
                else -> {
                    Spacer(Modifier.weight(1f))
                    focused?.let { Summary(it, overviewLines = if (announcement.isEmpty()) 3 else 2) }
                    Spacer(Modifier.height(14.dp))
                    Shelves(
                        rows = rows,
                        startKey = focused?.key,
                        onFocus = { onFocus(it.key) },
                        onSelect = { tile ->
                            when (tile) {
                                is Tile.Poster -> if (tile.title.playable) onOpen(tile.title)
                                is Tile.Continue -> onPlay(PlayRequest(tile.title, tile.source, tile.season, tile.episode))
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun TopBar(error: String?) {
    val clock by produceState(initialValue = "") {
        val format = SimpleDateFormat("HH:mm", Locale.getDefault())
        while (true) {
            value = format.format(Date())
            delay(15_000)
        }
    }
    Row(
        Modifier.fillMaxWidth().padding(start = Edge, end = Edge, top = 30.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(9.dp).clip(CircleShape).background(Accent))
        Text("smotor", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 9.dp))
        Spacer(Modifier.weight(1f))
        if (error != null) {
            Text(error, color = Color(0xFFFF7B72), fontSize = 14.sp, modifier = Modifier.padding(end = 20.dp))
        }
        Text(clock, color = Soft, fontSize = 17.sp, fontWeight = FontWeight.Medium)
    }
}

/** The server's message to every screen; takes no space when there is none. */
@Composable
private fun Announcement(text: String) {
    var shown by remember { mutableStateOf(text) }
    if (text.isNotEmpty()) shown = text
    AnimatedVisibility(
        visible = text.isNotEmpty(),
        enter = fadeIn(tween(400)) + expandVertically(tween(400)),
        exit = fadeOut(tween(300)) + shrinkVertically(tween(300)),
    ) {
        Row(
            Modifier.padding(start = Edge, end = Edge, top = 14.dp).clip(CardShape)
                .background(Color.White.copy(alpha = 0.1f)).padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(Accent))
            Text(
                shown, color = Color.White, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 10.dp),
            )
        }
    }
}

/** Title, facts and synopsis of whatever card is focused. */
@Composable
private fun Summary(tile: Tile, overviewLines: Int) {
    AnimatedContent(
        targetState = tile.key,
        transitionSpec = { fadeIn(tween(350)) togetherWith fadeOut(tween(180)) },
        label = "summary",
        modifier = Modifier.padding(start = Edge),
    ) { _ ->
        val title = tile.title
        Column(Modifier.width(480.dp)) {
            Text(
                title.title, color = Color.White, fontSize = 36.sp, lineHeight = 40.sp,
                fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            val line = if (tile is Tile.Continue) continueLine(tile) else facts(title)
            if (line.isNotEmpty()) Text(line, color = Soft, fontSize = 15.sp, modifier = Modifier.padding(top = 6.dp))
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { RatingBadges(title.meta) }
            val overview = (tile as? Tile.Continue)?.episode?.overview?.takeIf { it.isNotEmpty() } ?: title.meta?.overview.orEmpty()
            if (overview.isNotEmpty()) {
                Text(
                    overview, color = Soft, fontSize = 15.sp, lineHeight = 21.sp,
                    maxLines = overviewLines, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 10.dp),
                )
            }
        }
    }
}

private fun continueLine(tile: Tile.Continue): String = buildList {
    if (tile.season != null && tile.episode != null) {
        add(episodeLabel(tile.season, tile.episode))
        if (tile.episode.name.isNotEmpty()) add(tile.episode.name)
    }
    add("осталось ${formatRuntime(((tile.progress.durationMs - tile.progress.positionMs) / 60_000).toInt().coerceAtLeast(1))}")
}.joinToString("  ·  ")

/** Height of the strip: one shelf in full plus the name of the next one. */
private val ShelfStripHeight = 250.dp

/** Where a focused card's top sits in the strip: just under its shelf's name. */
private val CardTopInStrip = 34.dp

/**
 * The shelves take the bottom of the screen: one in full, the next one
 * peeking in. Moving down brings the next shelf up into the same place.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Shelves(rows: List<Shelf>, startKey: String?, onFocus: (Tile) -> Unit, onSelect: (Tile) -> Unit) {
    val startRow = remember { rows.indexOfFirst { row -> row.tiles.any { it.key == startKey } }.coerceAtLeast(0) }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = startRow)
    val start = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { start.requestFocus() } }

    // By default a list scrolls just enough to reveal the focused card, which
    // leaves a shelf half-shown. Here the focused card always lands on one line.
    val sideways = LocalBringIntoViewSpec.current
    val cardTop = with(LocalDensity.current) { CardTopInStrip.toPx() }
    val pinned = remember(cardTop) {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) = offset - cardTop
        }
    }

    CompositionLocalProvider(LocalBringIntoViewSpec provides pinned) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth().height(ShelfStripHeight),
            // Room below the last shelf so that it too can rise to the top of the strip.
            contentPadding = PaddingValues(bottom = ShelfStripHeight),
            userScrollEnabled = false,
        ) {
            itemsIndexed(rows, key = { _, row -> row.name }) { rowIndex, row ->
                val startTile = remember(row.name) { row.tiles.indexOfFirst { it.key == startKey }.coerceAtLeast(0) }
                Column(Modifier.padding(bottom = 6.dp)) {
                    Text(
                        row.name, color = Soft, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(start = Edge),
                    )
                    // Inside a shelf, sideways scrolling keeps its usual behaviour.
                    CompositionLocalProvider(LocalBringIntoViewSpec provides sideways) {
                        LazyRow(
                            state = rememberLazyListState(initialFirstVisibleItemIndex = if (rowIndex == startRow) startTile else 0),
                            // Vertical padding leaves room for the focused card to grow.
                            contentPadding = PaddingValues(horizontal = Edge, vertical = 13.dp),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            itemsIndexed(row.tiles, key = { _, tile -> tile.key }) { index, tile ->
                                val modifier = (if (rowIndex == startRow && index == startTile) Modifier.focusRequester(start) else Modifier)
                                    .onFocusChanged { if (it.isFocused) onFocus(tile) }
                                when (tile) {
                                    is Tile.Poster -> PosterCard(tile.title, modifier) { onSelect(tile) }
                                    is Tile.Continue -> ContinueCard(tile, modifier) { onSelect(tile) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PosterCard(title: Title, modifier: Modifier, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = modifier.size(width = 112.dp, height = 168.dp),
        shape = CardDefaults.shape(CardShape),
        scale = CardDefaults.scale(focusedScale = 1.1f),
        border = CardDefaults.border(focusedBorder = FocusBorder),
        glow = CardDefaults.glow(focusedGlow = Glow(Color.White.copy(alpha = 0.28f), 14.dp)),
        colors = CardDefaults.colors(containerColor = Surface, focusedContainerColor = Surface),
    ) {
        Box(Modifier.fillMaxSize()) {
            val poster = title.meta?.posterUrl
            if (poster != null) {
                AsyncImage(model = poster, contentDescription = title.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                // No artwork: the name itself is the poster.
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF2A2D36), Surface))))
                Text(
                    title.title, color = Color.White, fontSize = 14.sp, lineHeight = 18.sp,
                    fontWeight = FontWeight.Medium, maxLines = 6, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.BottomStart).padding(10.dp),
                )
            }
            if (!title.ready) {
                Text(
                    "ищу раздачу…", color = Color.White, fontSize = 11.sp,
                    modifier = Modifier.align(Alignment.TopStart).padding(6.dp).clip(Pill)
                        .background(Color.Black.copy(alpha = 0.65f)).padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
    }
}

@Composable
private fun ContinueCard(tile: Tile.Continue, modifier: Modifier, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = modifier.size(width = 224.dp, height = 126.dp),
        shape = CardDefaults.shape(CardShape),
        scale = CardDefaults.scale(focusedScale = 1.07f),
        border = CardDefaults.border(focusedBorder = FocusBorder),
        glow = CardDefaults.glow(focusedGlow = Glow(Color.White.copy(alpha = 0.28f), 14.dp)),
        colors = CardDefaults.colors(containerColor = Surface, focusedContainerColor = Surface),
    ) {
        Box(Modifier.fillMaxSize()) {
            val image = tile.episode?.stillUrl ?: tile.title.meta?.backdropUrl
            if (image != null) {
                AsyncImage(model = image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.85f))))
            Column(Modifier.align(Alignment.BottomStart).padding(start = 10.dp, end = 10.dp, bottom = 10.dp)) {
                Text(tile.title.title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (tile.season != null && tile.episode != null) {
                    Text(episodeLabel(tile.season, tile.episode), color = Soft, fontSize = 12.sp, maxLines = 1)
                }
            }
            ProgressLine(tile.progress.fraction, Modifier.align(Alignment.BottomStart))
        }
    }
}

/** Placeholder cards while the catalogue loads. */
@Composable
private fun LoadingShelves() {
    val pulse by rememberInfiniteTransition(label = "loading").animateFloat(
        initialValue = 0.35f, targetValue = 0.8f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "pulse",
    )
    Spacer(Modifier.fillMaxWidth().height(0.dp))
    Column(Modifier.fillMaxSize().padding(start = Edge, bottom = 62.dp), verticalArrangement = Arrangement.Bottom) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.alpha(pulse)) {
            repeat(7) { Box(Modifier.size(width = 112.dp, height = 168.dp).clip(CardShape).background(Surface)) }
        }
    }
}

@Composable
private fun Notice(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, color = Soft, fontSize = 18.sp, lineHeight = 26.sp)
    }
}
