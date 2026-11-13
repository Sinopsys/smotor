// Copyright (c) 2026 sinopsys. Original project: smotor, https://github.com/Sinopsys/smotor
// Licensed under the GNU AGPL v3; see LICENSE, NOTICE and TRADEMARK.md.

package dev.local.smotor

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.window.Dialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One card on the home screen. */
private sealed interface Tile {
    val key: String

    /** A film or a series; opens its page. */
    data class Poster(val shelf: String, val title: Title) : Tile {
        override val key get() = "$shelf/${title.id}"
    }

    /** The file to go on with: one the viewer stopped in, or the episode after the last one finished. */
    data class Continue(
        val title: Title,
        val season: Season?,
        val episode: Episode?,
        val source: Source,
        val progress: Progress,
        /** True when this file was not started: it follows a finished episode. */
        val next: Boolean,
    ) : Tile {
        override val key get() = "continue/${title.id}"
    }

    /** An Internet Archive film that is not in the library. */
    data class Archive(val found: Found) : Tile {
        override val key get() = "archive/${found.id}"
    }
}

private val Tile.backdropUrl: String?
    get() = when (this) {
        is Tile.Poster -> title.meta?.backdropUrl
        is Tile.Continue -> title.meta?.backdropUrl
        is Tile.Archive -> null
    }

private data class Shelf(val name: String, val tiles: List<Tile>)

private const val NEW_FOR_SECONDS = 7 * 24 * 3600L
private const val MAX_GENRE_SHELVES = 6

/**
 * Builds the shelves. Personal ones come first; the browsing ones can leave
 * out what was already watched.
 */
private fun shelves(titles: List<Title>, archive: List<Found>): List<Shelf> = buildList {
    val playable = titles.filter { it.playable }
    val byId = playable.associateBy { it.id }
    fun posters(shelf: String, list: List<Title>) = list.map { Tile.Poster(shelf, it) }

    val continuing = playable.mapNotNull(::whereToGoOn).sortedByDescending { it.progress.watchedAt }
    if (continuing.isNotEmpty()) add(Shelf("Продолжить просмотр", continuing))

    val favorites = Library.favorites.mapNotNull(byId::get)
    if (favorites.isNotEmpty()) add(Shelf("Избранное", posters("favorites", favorites)))

    val later = Library.later.mapNotNull(byId::get)
    if (later.isNotEmpty()) add(Shelf("Посмотреть позже", posters("later", later)))

    val unfinished = playable.filter { title ->
        title.isSeries && !Library.isWatched(title) && title.seasons.any { s -> s.episodes.any { Library.progress(it)?.finished == true } }
    }
    if (unfinished.isNotEmpty()) add(Shelf("Не досмотрено", posters("unfinished", unfinished)))

    val browsable = if (Library.hideWatched) playable.filterNot(Library::isWatched) else playable

    val now = System.currentTimeMillis() / 1000
    val recent = browsable.filter { now - it.addedAt < NEW_FOR_SECONDS }.sortedByDescending { it.addedAt }
    // With a small library "recent" would just repeat the shelves below it.
    if (recent.isNotEmpty() && recent.size < browsable.size) add(Shelf("Недавно добавленные", posters("new", recent)))

    val series = browsable.filter { it.isSeries }
    val films = browsable.filter { !it.isSeries }
    if (series.isNotEmpty()) add(Shelf("Сериалы", posters("series", series)))
    if (films.isNotEmpty()) add(Shelf("Фильмы", posters("films", films)))

    // A genre earns a shelf once it has company.
    browsable.flatMap { title -> title.meta?.genres.orEmpty().map { it to title } }
        .groupBy({ it.first }, { it.second })
        .filter { it.value.size >= 2 }
        .entries.sortedByDescending { it.value.size }
        .take(MAX_GENRE_SHELVES)
        .forEach { (genre, list) ->
            add(Shelf(genre.replaceFirstChar { it.titlecase(Locale("ru")) }, posters("genre-$genre", list)))
        }

    val fresh = archive.filterNot { it.added }
    if (fresh.isNotEmpty()) add(Shelf("Internet Archive: общественное достояние", fresh.map { Tile.Archive(it) }))

    val pending = titles.filter { !it.playable }
    if (pending.isNotEmpty()) add(Shelf("Добавляются", posters("pending", pending)))
}

/**
 * The file of a title to go on with: the one most recently left unfinished,
 * or, when that one was finished, the episode after it.
 */
private fun whereToGoOn(title: Title): Tile.Continue? {
    data class Spot(val season: Season?, val episode: Episode?, val source: Source)

    val spots = buildList {
        title.sources.forEach { add(Spot(null, null, it)) }
        title.seasons.forEach { s -> s.episodes.forEach { e -> e.sources.forEach { add(Spot(s, e, it)) } } }
    }
    val (last, progress) = spots.mapNotNull { spot -> Library.progress(spot.source.key)?.let { spot to it } }
        .maxByOrNull { it.second.watchedAt } ?: return null
    if (progress.resumable) return Tile.Continue(title, last.season, last.episode, last.source, progress, next = false)
    if (!progress.finished || last.episode == null) return null

    val episodes = title.seasons.flatMap { s -> s.episodes.map { s to it } }
    val following = episodes.dropWhile { it.second !== last.episode }.drop(1).firstOrNull() ?: return null
    if (Library.progress(following.second)?.finished == true) return null
    val source = following.second.sources.firstOrNull { it.quality == last.source.quality } ?: following.second.sources.first()
    return Tile.Continue(title, following.first, following.second, source, Progress(0, 0, progress.watchedAt, false), next = true)
}

@Composable
fun HomeScreen(
    titles: List<Title>,
    focusKey: String?,
    onFocus: (String) -> Unit,
    onOpen: (Title) -> Unit,
    onPlay: (PlayRequest) -> Unit,
    onSearch: () -> Unit,
    onFound: (Found) -> Unit,
) {
    // The Archive's list changes once a day; the "already added" marks change with the library.
    var archive by remember { mutableStateOf(emptyList<Found>()) }
    LaunchedEffect(titles.size) {
        try {
            archive = Api.discover("")
        } catch (e: Exception) {
            // The shelf is a suggestion; without an answer it simply is not shown.
        }
    }

    val rows = shelves(titles, archive)
    val allTiles = rows.flatMap { it.tiles }
    val focused = allTiles.firstOrNull { it.key == focusKey } ?: allTiles.firstOrNull()

    Box(Modifier.fillMaxSize()) {
        Backdrop(focused?.backdropUrl)
        Column(Modifier.fillMaxSize()) {
            TopBar(onSearch)
            Announcement(Library.announcement)
            if (rows.isEmpty()) {
                Notice("Пока пусто.\nОткрой ${Api.baseUrl} на телефоне или компьютере и добавь магнет-ссылку или .torrent-файл.")
            } else {
                Spacer(Modifier.weight(1f))
                Row(Modifier.fillMaxWidth().padding(end = Edge), verticalAlignment = Alignment.Bottom) {
                    focused?.let { Summary(it, overviewLines = if (Library.announcement.isEmpty()) 3 else 2) }
                    Spacer(Modifier.weight(1f))
                    ShelfMap(rows.map { it.name }, current = rows.indexOfFirst { row -> row.tiles.any { it.key == focused?.key } })
                }
                Spacer(Modifier.height(14.dp))
                Shelves(
                    rows = rows,
                    startKey = focused?.key,
                    onFocus = { onFocus(it.key) },
                    onSelect = { tile ->
                        when (tile) {
                            is Tile.Poster -> if (tile.title.playable) onOpen(tile.title)
                            is Tile.Continue -> onPlay(PlayRequest(tile.title, tile.source, tile.season, tile.episode))
                            is Tile.Archive -> onFound(tile.found)
                        }
                    },
                )
            }
        }
    }
}

/** The home screen while the first answer from the server is on its way. */
@Composable
fun HomeLoading() {
    val pulse by rememberInfiniteTransition(label = "loading").animateFloat(
        initialValue = 0.35f, targetValue = 0.8f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "pulse",
    )
    Column(Modifier.fillMaxSize().padding(start = Edge, bottom = 62.dp), verticalArrangement = Arrangement.Bottom) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.alpha(pulse)) {
            repeat(7) { Box(Modifier.size(width = 112.dp, height = 168.dp).clip(CardShape).background(Surface)) }
        }
        // The start screen names the original author; NOTICE requires it of every build.
        Text(ABOUT_AUTHOR, color = Dim, fontSize = 12.sp, modifier = Modifier.padding(top = 18.dp))
    }
}

@Composable
private fun TopBar(onSearch: () -> Unit) {
    val clock by produceState(initialValue = "") {
        val format = SimpleDateFormat("HH:mm", Locale.getDefault())
        while (true) {
            value = format.format(Date())
            delay(15_000)
        }
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Row(
        Modifier.fillMaxWidth().padding(start = Edge, end = Edge, top = 26.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(9.dp).clip(CircleShape).background(Accent))
        Text("smotor", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.weight(1f))
        val trouble = when {
            Library.offline -> "Нет связи с сервером"
            else -> Updater.lastError
        }
        if (trouble != null) Text(trouble, color = Color(0xFFFF7B72), fontSize = 14.sp)

        val update = Library.update
        if (update != null) {
            ActionButton(Updater.status ?: "Обновить приложение", compact = true, primary = true) {
                Updater.lastError = null
                scope.launch { Updater.install(context) }
            }
        }
        ActionButton(if (Library.hideWatched) "Показывать просмотренное" else "Скрывать просмотренное", compact = true) {
            Library.toggleHideWatched()
        }
        ActionButton("Поиск", compact = true, onClick = onSearch)
        var about by remember { mutableStateOf(false) }
        ActionButton("О приложении", compact = true) { about = true }
        if (about) AboutDialog(onClose = { about = false })
        Text(clock, color = Soft, fontSize = 17.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 8.dp))
    }
}

/**
 * Who made the app and on what terms it may be used. The author line and the
 * link are required by the NOTICE file; removing them from a build breaks it.
 */
@Composable
private fun AboutDialog(onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose) {
        val close = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { close.requestFocus() } }
        Column(Modifier.width(560.dp).clip(RoundedCornerShape(20.dp)).background(Color(0xFF1B1D24)).padding(28.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(Accent))
                Text("smotor", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                Text("сборка ${BuildConfig.VERSION_NAME}", color = Dim, fontSize = 13.sp)
            }
            Text(ABOUT_AUTHOR, color = Color.White, fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.padding(top = 14.dp))
            Text(ABOUT_SOURCE, color = Accent, fontSize = 15.sp, modifier = Modifier.padding(top = 2.dp))
            Text(
                "Только для материалов в общественном достоянии или тех, на просмотр которых у вас есть лицензия. Только для некоммерческого использования.",
                color = Soft, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(top = 14.dp),
            )
            Text(
                "Код открыт по лицензии GNU AGPL v3. Название и знак smotor принадлежат автору; сборки из изменённого кода выпускаются под другим названием.",
                color = Dim, fontSize = 13.sp, lineHeight = 19.sp, modifier = Modifier.padding(top = 10.dp),
            )
            ActionButton("Закрыть", Modifier.padding(top = 20.dp).focusRequester(close), primary = true, onClick = onClose)
        }
    }
}

internal const val ABOUT_SOURCE = "github.com/Sinopsys/smotor"
internal const val ABOUT_AUTHOR = "Оригинальный плеер и приложение smotor разработаны sinopsys"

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
            Modifier.padding(start = Edge, end = Edge, top = 12.dp).clip(CardShape)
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
        Column(Modifier.width(480.dp)) {
            val (heading, line, overview) = when (tile) {
                is Tile.Poster -> Triple(tile.title.title, facts(tile.title), tile.title.meta?.overview.orEmpty())
                is Tile.Continue -> Triple(
                    tile.title.title, continueLine(tile),
                    tile.episode?.overview?.takeIf { it.isNotEmpty() } ?: tile.title.meta?.overview.orEmpty(),
                )
                is Tile.Archive -> Triple(
                    tile.found.title,
                    listOfNotNull(tile.found.year.takeIf { it > 0 }?.toString(), "Internet Archive", "нет в библиотеке").joinToString("  ·  "),
                    tile.found.description,
                )
            }
            Text(
                heading, color = Color.White, fontSize = 36.sp, lineHeight = 40.sp,
                fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            if (line.isNotEmpty()) Text(line, color = Soft, fontSize = 15.sp, modifier = Modifier.padding(top = 6.dp))
            val meta = (tile as? Tile.Poster)?.title?.meta ?: (tile as? Tile.Continue)?.title?.meta
            if (meta != null) {
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { RatingBadges(meta) }
            }
            if (overview.isNotEmpty()) {
                Text(
                    overview, color = Soft, fontSize = 15.sp, lineHeight = 21.sp,
                    maxLines = overviewLines, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 10.dp),
                )
            }
        }
    }
}

private const val SHELF_MAP_WINDOW = 7

/**
 * The names of the shelves with the current one marked, so the viewer sees
 * where they are and what is above and below. A long list shows the part
 * around the current shelf and says how many more lie each way.
 */
@Composable
private fun ShelfMap(names: List<String>, current: Int) {
    if (names.size < 2 || current < 0) return
    val from = (current - SHELF_MAP_WINDOW / 2).coerceAtMost(names.size - SHELF_MAP_WINDOW).coerceAtLeast(0)
    val to = (from + SHELF_MAP_WINDOW).coerceAtMost(names.size)
    val shadow = Shadow(Color.Black.copy(alpha = 0.8f), blurRadius = 8f)

    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        ShelfMapMore(if (from > 0) "▲  ещё $from" else "", shadow)
        for (index in from until to) {
            val here = index == current
            val color by animateColorAsState(if (here) Color.White else Dim, tween(250), label = "shelf")
            val mark by animateDpAsState(if (here) 18.dp else 6.dp, tween(250), label = "mark")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    names[index], color = color, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = if (here) FontWeight.SemiBold else FontWeight.Normal,
                    style = TextStyle(shadow = shadow),
                    modifier = Modifier.widthIn(max = 230.dp),
                )
                Box(Modifier.width(26.dp), contentAlignment = Alignment.CenterEnd) {
                    Box(Modifier.size(width = mark, height = 3.dp).clip(Pill).background(if (here) Accent else Color.White.copy(alpha = 0.3f)))
                }
            }
        }
        ShelfMapMore(if (to < names.size) "▼  ещё ${names.size - to}" else "", shadow)
    }
}

/** The line above or below the map; keeps its height when empty so the map does not jump. */
@Composable
private fun ShelfMapMore(text: String, shadow: Shadow) {
    Text(text, color = Dim, fontSize = 11.sp, style = TextStyle(shadow = shadow), modifier = Modifier.padding(end = 26.dp))
}

private fun continueLine(tile: Tile.Continue): String = buildList {
    if (tile.season != null && tile.episode != null) {
        add(episodeLabel(tile.season, tile.episode))
        if (tile.episode.name.isNotEmpty()) add(tile.episode.name)
    }
    if (tile.next) {
        add("следующая серия")
    } else {
        add("осталось ${formatRuntime(((tile.progress.durationMs - tile.progress.positionMs) / 60_000).toInt().coerceAtLeast(1))}")
    }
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
                                    is Tile.Archive -> ArchiveCard(tile.found, modifier) { onSelect(tile) }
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
private fun ContinueCard(tile: Tile.Continue, modifier: Modifier, onClick: () -> Unit) {
    FocusCard(224.dp, 126.dp, modifier, focusedScale = 1.07f, onClick = onClick) {
        Box(Modifier.fillMaxSize()) {
            val image = tile.episode?.stillUrl ?: tile.title.meta?.backdropUrl
            if (image != null) {
                AsyncImage(model = image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                NoArtwork()
            }
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.85f))))
            Column(Modifier.align(Alignment.BottomStart).padding(start = 10.dp, end = 10.dp, bottom = 10.dp)) {
                Text(tile.title.title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (tile.season != null && tile.episode != null) {
                    Text(episodeLabel(tile.season, tile.episode), color = Soft, fontSize = 12.sp, maxLines = 1)
                }
            }
            if (tile.next) {
                CardTag("следующая серия", Modifier.align(Alignment.TopStart))
            } else {
                ProgressLine(tile.progress.fraction, Modifier.align(Alignment.BottomStart))
            }
        }
    }
}

@Composable
private fun Notice(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, color = Soft, fontSize = 18.sp, lineHeight = 26.sp)
    }
}
