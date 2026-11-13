// Copyright (c) 2026 sinopsys. Original project: smotor, https://github.com/Sinopsys/smotor
// Licensed under the GNU AGPL v3; see LICENSE, NOTICE and TRADEMARK.md.

package dev.local.smotor

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ListItem
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import kotlinx.coroutines.launch

/** Loading state of a file's track list. */
private sealed interface TrackState {
    data object Loading : TrackState
    data object Failed : TrackState
    data class Ready(val info: MediaInfo) : TrackState
}

private const val CHOICE_QUALITY = "quality"
private const val CHOICE_AUDIO = "audio"

/**
 * Which version and which audio track will play. It starts from what the
 * viewer picked for this title last time and follows their changes.
 */
@Stable
private class PlayChoice(val titleId: String, val sources: List<Source>) {
    var source by mutableStateOf(preferredSource())
        private set
    var tracks by mutableStateOf<TrackState>(TrackState.Loading)
    /** null until tracks are known or when the file's own default should play. */
    var audioIndex by mutableStateOf<Int?>(null)
        private set

    private fun preferredSource(): Source {
        val remembered = Library.choice(titleId, CHOICE_QUALITY)
        return sources.firstOrNull { it.quality == remembered } ?: sources.maxBy { qualityRank(it.quality) }
    }

    fun pickSource(picked: Source) {
        source = picked
        Library.rememberChoice(titleId, CHOICE_QUALITY, picked.quality)
    }

    fun pickAudio(track: AudioTrack) {
        audioIndex = track.index
        Library.rememberChoice(titleId, CHOICE_AUDIO, audioIdentity(track))
    }

    /** Called when a file's tracks arrive: re-applies the remembered audio to them. */
    fun tracksLoaded(info: MediaInfo) {
        val remembered = Library.choice(titleId, CHOICE_AUDIO)
        audioIndex = info.audio.firstOrNull { audioIdentity(it) == remembered }?.index
        tracks = TrackState.Ready(info)
    }

    val audio: List<AudioTrack> get() = (tracks as? TrackState.Ready)?.info?.audio.orEmpty()

    val currentAudio: AudioTrack?
        get() = audio.firstOrNull { it.index == audioIndex } ?: audio.firstOrNull { it.default } ?: audio.firstOrNull()

    /** Tracks are recognised across files by language and name, not by position. */
    private fun audioIdentity(track: AudioTrack) = "${track.language}|${track.title}"

    private fun qualityRank(quality: String): Int = when {
        quality.startsWith("4K") -> 4
        quality.startsWith("1080") -> 3
        quality.startsWith("720") -> 2
        quality.startsWith("SD") -> 1
        else -> 0
    }
}

@Composable
private fun rememberPlayChoice(titleId: String, sources: List<Source>): PlayChoice {
    val choice = remember(titleId, sources.map { it.key }) { PlayChoice(titleId, sources) }
    LaunchedEffect(choice, choice.source.key) {
        choice.tracks = TrackState.Loading
        try {
            choice.tracksLoaded(Api.media(choice.source))
        } catch (e: Exception) {
            choice.tracks = TrackState.Failed
        }
    }
    return choice
}

private fun qualityName(source: Source, info: MediaInfo? = null): String =
    source.quality.ifEmpty { info?.video?.let(::resolutionName) ?: "Оригинал" }

@Composable
fun TitleScreen(title: Title, onPlay: (PlayRequest) -> Unit, onOpen: (titleId: String) -> Unit) {
    Box(Modifier.fillMaxSize()) {
        Backdrop(title.meta?.backdropUrl, dimmed = title.isSeries)
        if (!title.playable) {
            // The page can outlive its files: after a server restart a torrent
            // has none until its description arrives again.
            TitlePending(title)
        } else if (title.isSeries) {
            SeriesScreen(title, onPlay, onOpen)
        } else {
            FilmScreen(title, onPlay, onOpen)
        }
    }
}

/** A title whose files the server cannot name yet. */
@Composable
private fun TitlePending(title: Title) {
    Column(Modifier.fillMaxSize().padding(start = Edge, end = Edge), verticalArrangement = Arrangement.Center) {
        Text(title.title, color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(
            "Сервер ещё получает описание раздачи. Страница откроется сама, как только файлы станут известны.",
            color = Soft, fontSize = 16.sp, lineHeight = 23.sp, modifier = Modifier.padding(top = 12.dp).width(TextColumn),
        )
    }
}

/** How much of the screen the top part of a title's page takes; the rest peeks in from below. */
private val PeekBelow = 44.dp

/** Width of running text on a title's page; the artwork keeps the rest. */
private val TextColumn = 600.dp

/** Room kept under a focused row on a title's page, so it does not sit on the screen's edge. */
private val RoomUnderFocus = 26.dp

/** How rows inside a title's page scroll sideways: the platform's usual way. */
@OptIn(ExperimentalFoundationApi::class)
private val LocalRowScrolling = compositionLocalOf<BringIntoViewSpec?> { null }

/**
 * Turns off the platform's own vertical scrolling-to-focus on a title's page.
 * It pulls the focused element a third of the way down the screen, which
 * pushed the title off the top as soon as "Play" took focus. The page's
 * sections scroll themselves instead (see [PageSection]).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PageScrolling(content: @Composable () -> Unit) {
    val rows = LocalBringIntoViewSpec.current
    val still = remember {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) = 0f
        }
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides still, LocalRowScrolling provides rows, content = content)
}

/**
 * One block of a title's page. When focus enters it, the page scrolls just
 * far enough for the whole block to be on screen; the first block brings the
 * page back to its top.
 */
@Composable
private fun PageSection(scroll: ScrollState, first: Boolean = false, content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val screen = with(density) { LocalConfiguration.current.screenHeightDp.dp.toPx() }
    val room = with(density) { RoomUnderFocus.toPx() }
    var bottom by remember { mutableFloatStateOf(0f) }
    Column(
        Modifier
            // Measured within the scrolling content, so it does not change as the page scrolls.
            .onGloballyPositioned { bottom = it.positionInParent().y + it.size.height }
            .onFocusChanged {
                if (it.hasFocus) {
                    val target = if (first) 0 else (bottom + room - screen).toInt().coerceAtLeast(0)
                    scope.launch { scroll.animateScrollTo(target) }
                }
            }
    ) {
        content()
    }
}

/** A sideways row inside a page: it must not inherit the page's vertical rule. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SidewaysRow(content: @Composable () -> Unit) {
    val rows = LocalRowScrolling.current ?: return content()
    CompositionLocalProvider(LocalBringIntoViewSpec provides rows, content = content)
}

// ---- film ----

@Composable
private fun FilmScreen(title: Title, onPlay: (PlayRequest) -> Unit, onOpen: (String) -> Unit) {
    val choice = rememberPlayChoice(title.id, title.sources)
    val info = (choice.tracks as? TrackState.Ready)?.info
    val progress = Library.progress(choice.source.key)
    val resumable = progress?.resumable == true
    var sheetOpen by remember { mutableStateOf(false) }

    val playButton = remember { FocusRequester() }
    LaunchedEffect(title.id) { runCatching { playButton.requestFocus() } }
    fun play(startOver: Boolean) = onPlay(PlayRequest(title, choice.source, audioIndex = choice.audioIndex, startOver = startOver))

    val scroll = rememberScrollState()
    val heroHeight = LocalConfiguration.current.screenHeightDp.dp - PeekBelow

    PageScrolling {
    Column(Modifier.fillMaxSize().verticalScroll(scroll).focusProperties { canFocus = !sheetOpen }) {
        PageSection(scroll, first = true) {
        Column(
            Modifier.height(heroHeight).padding(start = Edge, bottom = 14.dp),
            verticalArrangement = Arrangement.Bottom,
        ) {
            Text(
                title.title, color = Color.White, fontSize = 40.sp, lineHeight = 44.sp,
                fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.width(TextColumn),
            )
            Text(facts(title), color = Soft, fontSize = 15.sp, modifier = Modifier.padding(top = 8.dp))
            Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RatingBadges(title.meta)
                info?.video?.let { video ->
                    Badge(qualityName(choice.source, info))
                    if (video.hdr) Badge("HDR")
                    Badge(codecName(video.codec))
                }
            }
            val overview = title.meta?.overview.orEmpty()
            if (overview.isNotEmpty()) {
                Text(
                    overview, color = Soft, fontSize = 15.sp, lineHeight = 21.sp,
                    maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 14.dp).width(TextColumn),
                )
            }
            Credits(title)
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                ActionButton(
                    text = if (resumable) "▶  Продолжить с ${formatTime(progress!!.positionMs)}" else "▶  Смотреть",
                    modifier = Modifier.focusRequester(playButton), primary = true,
                ) { play(startOver = false) }
                if (resumable) ActionButton("С начала") { play(startOver = true) }
                if (title.sources.size > 1 || choice.audio.size > 1) {
                    ActionButton("Качество и озвучка") { sheetOpen = true }
                }
            }
            TitleActions(title, Modifier.padding(top = 10.dp))
            Text(choiceLine(choice), color = Dim, fontSize = 13.sp, maxLines = 1, modifier = Modifier.padding(top = 10.dp).height(18.dp))
        }
        }
        Extras(title, scroll, onOpen)
    }
    }

    PlaySheet(
        visible = sheetOpen,
        caption = "",
        heading = title.title,
        choice = choice,
        progress = progress,
        onPlay = { startOver ->
            sheetOpen = false
            play(startOver)
        },
        onClose = { sheetOpen = false },
    )
}

/** "720p · Русский · 5.1 · AC3", or what is still loading. */
private fun choiceLine(choice: PlayChoice): String = when (val tracks = choice.tracks) {
    TrackState.Loading -> "Читаю дорожки из раздачи…"
    TrackState.Failed -> "Не удалось прочитать дорожки — озвучку можно выбрать в плеере"
    is TrackState.Ready -> listOfNotNull(
        qualityName(choice.source, tracks.info),
        choice.currentAudio?.let(::audioName),
    ).joinToString("  ·  ")
}

/** Who made it, in one line. */
@Composable
private fun Credits(title: Title) {
    val people = title.meta?.directors.orEmpty().take(3)
    if (people.isEmpty()) return
    val role = when {
        title.isSeries -> "Создатели"
        people.size > 1 -> "Режиссёры"
        else -> "Режиссёр"
    }
    Text("$role: ${people.joinToString(", ")}", color = Dim, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 10.dp))
}

/** The small buttons every title has: trailer, lists, the "watched" mark. */
@Composable
private fun TitleActions(title: Title, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        val trailer = title.meta?.trailer.orEmpty()
        if (trailer.isNotEmpty()) ActionButton("Трейлер", compact = true) { openTrailer(context, trailer) }
        ActionButton(if (title.id in Library.favorites) "✓ В избранном" else "В избранное", compact = true) { Library.toggleFavorite(title) }
        ActionButton(if (title.id in Library.later) "✓ Отложено" else "Позже", compact = true) { Library.toggleLater(title) }
        val watched = Library.isWatched(title)
        ActionButton(if (watched) "✓ Просмотрено" else "Уже смотрел", compact = true) { Library.setWatched(title, !watched) }
    }
}

/** Trailers live on YouTube: its app plays them, a browser does if there is none. */
private fun openTrailer(context: Context, videoId: String) {
    for (address in listOf("vnd.youtube:$videoId", "https://www.youtube.com/watch?v=$videoId")) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address)))
            return
        } catch (e: ActivityNotFoundException) {
            // Try the next way of opening it.
        }
    }
}

// ---- below the fold: people and related titles ----

@Composable
private fun Extras(title: Title, scroll: ScrollState, onOpen: (String) -> Unit) {
    val meta = title.meta ?: return
    val library = Library.titles.orEmpty().associateBy { it.id }

    if (meta.cast.isNotEmpty()) {
        PageSection(scroll) {
            ExtrasLabel("В ролях")
            SidewaysRow {
                val first = remember { FocusRequester() }
                LazyRow(
                    modifier = Modifier.enterAtCard(first),
                    contentPadding = PaddingValues(horizontal = Edge, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    itemsIndexed(meta.cast, key = { _, person -> person.name + person.character }) { index, person ->
                        PersonCard(person, if (index == 0) Modifier.focusRequester(first) else Modifier)
                    }
                }
            }
        }
    }
    meta.collection?.takeIf { it.parts.size > 1 }?.let { collection ->
        PageSection(scroll) {
            ExtrasLabel(collection.name)
            RelatedRow(collection.parts, library, onOpen)
        }
    }
    // What is already in the library comes first: those can be opened.
    val similar = meta.similar.sortedByDescending { it.titleId in library }
    if (similar.isNotEmpty()) {
        PageSection(scroll) {
            ExtrasLabel("Похожие")
            RelatedRow(similar, library, onOpen)
        }
    }
    Spacer(Modifier.height(30.dp))
}

@Composable
private fun ExtrasLabel(text: String) {
    Text(text, color = Soft, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = Edge, top = 12.dp))
}

@Composable
private fun PersonCard(person: Person, modifier: Modifier = Modifier) {
    Column(Modifier.width(96.dp)) {
        FocusCard(96.dp, 128.dp, modifier, onClick = {}) {
            if (person.photoUrl != null) {
                AsyncImage(model = person.photoUrl, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                NoArtwork()
                Text(
                    person.name.take(1), color = Color.White.copy(alpha = 0.7f), fontSize = 36.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
        }
        Text(person.name, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
        if (person.character.isNotEmpty()) {
            Text(person.character, color = Dim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** How strongly the artwork of a title that is not in the library shows. */
private const val NotInLibraryAlpha = 0.45f

/** Posters of related titles. Those in the library open; the rest are faded and only for reference. */
@Composable
private fun RelatedRow(related: List<Related>, library: Map<String, Title>, onOpen: (String) -> Unit) {
    SidewaysRow {
    val first = remember { FocusRequester() }
    LazyRow(
        modifier = Modifier.enterAtCard(first),
        contentPadding = PaddingValues(horizontal = Edge, vertical = 13.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        itemsIndexed(related, key = { _, item -> item.titleId }) { index, item ->
            val entry = if (index == 0) Modifier.focusRequester(first) else Modifier
            val owned = library[item.titleId]
            if (owned != null) {
                PosterCard(owned, entry) { onOpen(owned.id) }
            } else {
                FocusCard(112.dp, 168.dp, entry, focusedScale = 1.05f, onClick = {}) {
                    // Only the artwork is faded. Fading the card would fade its focus outline too.
                    if (item.posterUrl != null) {
                        AsyncImage(
                            model = item.posterUrl, contentDescription = item.title, contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize().alpha(NotInLibraryAlpha),
                        )
                    } else {
                        NoArtwork()
                        Text(
                            item.title, color = Color.White, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 6, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.align(Alignment.BottomStart).padding(10.dp).alpha(NotInLibraryAlpha),
                        )
                    }
                }
            }
        }
    }
    }
}

// ---- series ----

@Composable
private fun SeriesScreen(title: Title, onPlay: (PlayRequest) -> Unit, onOpen: (String) -> Unit) {
    // Open on the season and episode the viewer is in the middle of.
    val (startSeason, startEpisode) = remember(title.id) { whereToContinue(title) }
    var seasonIndex by remember(title.id) { mutableStateOf(startSeason) }
    val season = title.seasons.getOrNull(seasonIndex) ?: title.seasons.first()
    var focusedEpisode by remember(title.id, seasonIndex) { mutableStateOf(season.episodes.getOrNull(startEpisode) ?: season.episodes.first()) }
    var picked by remember(title.id) { mutableStateOf<Episode?>(null) }
    // Grows each time the play sheet closes, so the episode strip takes the remote back.
    var sheetClosings by remember(title.id) { mutableIntStateOf(0) }
    LaunchedEffect(picked) { if (picked == null) sheetClosings++ }

    val scroll = rememberScrollState()
    val heroHeight = LocalConfiguration.current.screenHeightDp.dp - PeekBelow
    val manySeasons = title.seasons.size > 1

    PageScrolling {
    Column(Modifier.fillMaxSize().verticalScroll(scroll).focusProperties { canFocus = picked == null }) {
        PageSection(scroll, first = true) {
        Column(Modifier.height(heroHeight)) {
            Column(Modifier.padding(start = Edge, top = 40.dp)) {
                Text(
                    title.title, color = Color.White, fontSize = 34.sp, lineHeight = 38.sp,
                    fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(facts(title), color = Soft, fontSize = 15.sp, modifier = Modifier.padding(top = 6.dp))
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { RatingBadges(title.meta) }
                TitleActions(title, Modifier.padding(top = 12.dp))
                EpisodeBlurb(title, season, focusedEpisode, lines = if (manySeasons) 1 else 2)
            }
            Spacer(Modifier.weight(1f))
            if (manySeasons) {
                Row(Modifier.padding(start = Edge, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    title.seasons.forEachIndexed { index, s ->
                        ActionButton("Сезон ${s.number}", primary = index == seasonIndex, compact = true) { seasonIndex = index }
                    }
                }
            }
            EpisodeStrip(
                title = title,
                season = season,
                startIndex = if (seasonIndex == startSeason) startEpisode else 0,
                refocus = sheetClosings,
                onFocus = { focusedEpisode = it },
                onSelect = { picked = it },
            )
            Spacer(Modifier.height(6.dp))
        }
        }
        Extras(title, scroll, onOpen)
    }
    }

    val episode = picked ?: focusedEpisode
    val choice = rememberPlayChoice(title.id, episode.sources)
    PlaySheet(
        visible = picked != null,
        caption = episodeLabel(season, episode),
        heading = episode.name.ifEmpty { title.title },
        choice = choice,
        progress = Library.progress(choice.source.key),
        onPlay = { startOver ->
            picked = null
            onPlay(PlayRequest(title, choice.source, season, episode, choice.audioIndex, startOver))
        },
        onClose = { picked = null },
    )
}

/** Index of the season and episode to land on: the unfinished one, else the first. */
private fun whereToContinue(title: Title): Pair<Int, Int> {
    var best: Triple<Int, Int, Long>? = null
    title.seasons.forEachIndexed { s, season ->
        season.episodes.forEachIndexed { e, episode ->
            val latest = Library.progress(episode) ?: return@forEachIndexed
            // After a finished episode the next one is where the viewer is.
            val target = if (latest.finished && e + 1 < season.episodes.size) e + 1 else e
            if (best == null || latest.watchedAt > best!!.third) best = Triple(s, target, latest.watchedAt)
        }
    }
    return best?.let { it.first to it.second } ?: (0 to 0)
}

/** What the focused episode is about; falls back to the series synopsis. */
@Composable
private fun EpisodeBlurb(title: Title, season: Season, episode: Episode, lines: Int) {
    AnimatedContent(
        targetState = episode,
        transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(150)) },
        label = "episode",
        modifier = Modifier.padding(top = 14.dp),
    ) { current ->
        Column {
            val heading = listOf(episodeLabel(season, current), current.name).filter { it.isNotEmpty() }.joinToString("  ·  ")
            Text(heading, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val text = current.overview.ifEmpty { title.meta?.overview.orEmpty() }
            if (text.isNotEmpty()) {
                Text(
                    text, color = Soft, fontSize = 15.sp, lineHeight = 21.sp,
                    maxLines = lines, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp).width(TextColumn),
                )
            }
        }
    }
}

@Composable
private fun EpisodeStrip(
    title: Title,
    season: Season,
    startIndex: Int,
    /** Changes whenever the strip should take focus back, onto the episode it was last on. */
    refocus: Int,
    onFocus: (Episode) -> Unit,
    onSelect: (Episode) -> Unit,
) {
    // The strip remembers which episode it was on: that is where focus returns
    // after the play sheet or the player, and where it lands coming from another row.
    val cards = remember(season.number) { mutableMapOf<Int, FocusRequester>() }
    var current by remember(season.number) { mutableIntStateOf(startIndex) }
    val here = cards.getOrPut(current) { FocusRequester() }
    LaunchedEffect(title.id, season.number, refocus) { runCatching { here.requestFocus() } }
    SidewaysRow {
    LazyRow(
        modifier = Modifier.enterAtCard(here),
        state = rememberLazyListState(initialFirstVisibleItemIndex = startIndex),
        contentPadding = PaddingValues(horizontal = Edge, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        itemsIndexed(season.episodes, key = { _, e -> e.number }) { index, episode ->
            EpisodeCard(
                title = title,
                episode = episode,
                progress = Library.progress(episode),
                modifier = Modifier.focusRequester(cards.getOrPut(index) { FocusRequester() })
                    .onFocusChanged {
                        if (it.isFocused) {
                            current = index
                            onFocus(episode)
                        }
                    },
                onClick = { onSelect(episode) },
            )
        }
    }
    }
}

@Composable
private fun EpisodeCard(title: Title, episode: Episode, progress: Progress?, modifier: Modifier, onClick: () -> Unit) {
    Column(Modifier.width(224.dp)) {
        FocusCard(224.dp, 126.dp, modifier, focusedScale = 1.06f, onClick = onClick) {
            val still = episode.stillUrl
            if (still != null) {
                AsyncImage(model = still, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                // No frame from the catalogue: the series artwork, with the number carrying the card.
                val artwork = title.meta?.backdropUrl
                if (artwork != null) {
                    AsyncImage(model = artwork, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)))
                } else {
                    NoArtwork()
                }
                Text(
                    episode.number.toString(), color = Color.White.copy(alpha = 0.9f), fontSize = 44.sp,
                    fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.Center),
                )
            }
            if (progress?.finished == true) CardTag("просмотрено", Modifier.align(Alignment.TopEnd))
            if (progress?.resumable == true) ProgressLine(progress.fraction, Modifier.align(Alignment.BottomStart))
        }
        Text(
            "${episode.number}. ${episode.name.ifEmpty { "Серия ${episode.number}" }}",
            color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 10.dp, start = 2.dp),
        )
        val details = listOfNotNull(
            episode.runtimeMinutes.takeIf { it > 0 }?.let(::formatRuntime),
            if (episode.sources.size > 1) "версий: ${episode.sources.size}" else episode.sources.first().quality.takeIf { it.isNotEmpty() },
        ).joinToString("  ·  ")
        Text(details, color = Dim, fontSize = 12.sp, maxLines = 1, modifier = Modifier.padding(top = 2.dp, start = 2.dp))
    }
}

// ---- choosing what plays ----

/**
 * The last step before playback: start it, or first change the version and
 * the audio track. Slides in from the right and takes the remote.
 */
@Composable
private fun PlaySheet(
    visible: Boolean,
    caption: String,
    heading: String,
    choice: PlayChoice,
    progress: Progress?,
    onPlay: (startOver: Boolean) -> Unit,
    onClose: () -> Unit,
) {
    BackHandler(enabled = visible) { onClose() }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(260)) + slideInHorizontally(tween(260)) { it / 3 },
            exit = fadeOut(tween(220)) + slideOutHorizontally(tween(220)) { it / 3 },
        ) {
            val playButton = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { playButton.requestFocus() } }
            val resumable = progress?.resumable == true
            Box(
                Modifier.fillMaxHeight().width(470.dp)
                    .background(Brush.horizontalGradient(0f to Color.Transparent, 0.22f to Color.Black.copy(alpha = 0.94f), 1f to Color.Black.copy(alpha = 0.98f)))
                    .padding(start = 120.dp, end = Edge)
            ) {
                LazyColumn(
                    contentPadding = PaddingValues(top = 44.dp, bottom = 30.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    item {
                        if (caption.isNotEmpty()) Text(caption, color = Dim, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text(
                            heading, color = Color.White, fontSize = 23.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold,
                            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp, bottom = 14.dp),
                        )
                    }
                    item {
                        ActionButton(
                            text = if (resumable) "▶  Продолжить с ${formatTime(progress!!.positionMs)}" else "▶  Смотреть",
                            modifier = Modifier.fillMaxWidth().focusRequester(playButton), primary = true,
                        ) { onPlay(false) }
                    }
                    if (resumable) {
                        item { ActionButton("С начала", Modifier.fillMaxWidth().padding(top = 4.dp)) { onPlay(true) } }
                    }

                    item { SectionLabel("Качество") }
                    if (choice.sources.size > 1) {
                        itemsIndexed(choice.sources, key = { _, s -> s.key }) { _, source ->
                            Option(
                                text = qualityName(source),
                                detail = formatSize(source.size),
                                selected = source.key == choice.source.key,
                            ) { choice.pickSource(source) }
                        }
                    } else {
                        item { SingleValue(qualityName(choice.source, (choice.tracks as? TrackState.Ready)?.info) + "  ·  " + formatSize(choice.source.size)) }
                    }

                    item { SectionLabel("Озвучка") }
                    when (choice.tracks) {
                        TrackState.Loading -> item { SingleValue("Читаю дорожки из раздачи…") }
                        TrackState.Failed -> item { SingleValue("Не удалось прочитать — выбрать можно в плеере") }
                        is TrackState.Ready -> if (choice.audio.size > 1) {
                            val current = choice.currentAudio
                            itemsIndexed(choice.audio, key = { _, t -> "audio-${t.index}" }) { _, track ->
                                Option(text = audioName(track), detail = "", selected = track.index == current?.index) { choice.pickAudio(track) }
                            }
                        } else {
                            item { SingleValue(choice.currentAudio?.let(::audioName) ?: "Нет звуковых дорожек") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, color = Dim, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 18.dp, bottom = 2.dp))
}

/** A setting with nothing to choose from: shown, not focusable. */
@Composable
private fun SingleValue(text: String) {
    Text(text, color = Soft, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(vertical = 4.dp))
}

@Composable
private fun Option(text: String, detail: String, selected: Boolean, onClick: () -> Unit) {
    ListItem(
        selected = false,
        onClick = onClick,
        leadingContent = {
            Box(Modifier.size(8.dp).clip(CircleShape).background(if (selected) Accent else Color.Transparent))
        },
        headlineContent = { Text(text, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        trailingContent = if (detail.isNotEmpty()) ({ Text(detail, fontSize = 13.sp) }) else null,
    )
}
