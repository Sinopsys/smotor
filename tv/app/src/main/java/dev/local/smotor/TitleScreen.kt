package dev.local.smotor

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.ListItem
import androidx.tv.material3.Text
import coil.compose.AsyncImage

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
private class PlayChoice(val titleId: String, val sources: List<Source>, private val watch: WatchStore) {
    var source by mutableStateOf(preferredSource())
        private set
    var tracks by mutableStateOf<TrackState>(TrackState.Loading)
    /** null until tracks are known or when the file's own default should play. */
    var audioIndex by mutableStateOf<Int?>(null)
        private set

    private fun preferredSource(): Source {
        val remembered = watch.choice(titleId, CHOICE_QUALITY)
        return sources.firstOrNull { it.quality == remembered } ?: sources.maxBy { qualityRank(it.quality) }
    }

    fun pickSource(picked: Source) {
        source = picked
        watch.rememberChoice(titleId, CHOICE_QUALITY, picked.quality)
    }

    fun pickAudio(track: AudioTrack) {
        audioIndex = track.index
        watch.rememberChoice(titleId, CHOICE_AUDIO, audioIdentity(track))
    }

    /** Called when a file's tracks arrive: re-applies the remembered audio to them. */
    fun tracksLoaded(info: MediaInfo) {
        val remembered = watch.choice(titleId, CHOICE_AUDIO)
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
private fun rememberPlayChoice(titleId: String, sources: List<Source>, watch: WatchStore): PlayChoice {
    val choice = remember(titleId, sources.map { it.key }) { PlayChoice(titleId, sources, watch) }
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
fun TitleScreen(title: Title, watch: WatchStore, resumeTick: Int, onPlay: (PlayRequest) -> Unit) {
    Box(Modifier.fillMaxSize()) {
        Backdrop(title.meta?.backdropUrl, dimmed = title.isSeries)
        if (title.isSeries) {
            SeriesScreen(title, watch, resumeTick, onPlay)
        } else {
            FilmScreen(title, watch, resumeTick, onPlay)
        }
    }
}

// ---- film ----

@Composable
private fun FilmScreen(title: Title, watch: WatchStore, resumeTick: Int, onPlay: (PlayRequest) -> Unit) {
    val choice = rememberPlayChoice(title.id, title.sources, watch)
    val info = (choice.tracks as? TrackState.Ready)?.info
    val progress = remember(choice.source.key, resumeTick) { watch.progress(choice.source.key) }
    val resumable = progress?.resumable == true
    var sheetOpen by remember { mutableStateOf(false) }

    val playButton = remember { FocusRequester() }
    LaunchedEffect(title.id) { runCatching { playButton.requestFocus() } }
    fun play(startOver: Boolean) = onPlay(PlayRequest(title, choice.source, audioIndex = choice.audioIndex, startOver = startOver))

    Column(
        Modifier.fillMaxHeight().padding(start = Edge, bottom = 40.dp).width(560.dp)
            .focusProperties { canFocus = !sheetOpen },
        verticalArrangement = Arrangement.Bottom,
    ) {
        Text(
            title.title, color = Color.White, fontSize = 40.sp, lineHeight = 44.sp,
            fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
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
                maxLines = 5, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 14.dp),
            )
        }
        Spacer(Modifier.height(22.dp))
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
        Text(choiceLine(choice), color = Dim, fontSize = 13.sp, maxLines = 1, modifier = Modifier.padding(top = 12.dp).height(18.dp))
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

// ---- series ----

@Composable
private fun SeriesScreen(title: Title, watch: WatchStore, resumeTick: Int, onPlay: (PlayRequest) -> Unit) {
    // Open on the season and episode the viewer is in the middle of.
    val (startSeason, startEpisode) = remember(title.id, resumeTick) { whereToContinue(title, watch) }
    var seasonIndex by remember(title.id) { mutableStateOf(startSeason) }
    val season = title.seasons.getOrNull(seasonIndex) ?: title.seasons.first()
    var focusedEpisode by remember(title.id, seasonIndex) { mutableStateOf(season.episodes.getOrNull(startEpisode) ?: season.episodes.first()) }
    var picked by remember(title.id) { mutableStateOf<Episode?>(null) }

    Column(Modifier.fillMaxSize().focusProperties { canFocus = picked == null }) {
        Column(Modifier.padding(start = Edge, top = 64.dp).width(600.dp)) {
            Text(
                title.title, color = Color.White, fontSize = 34.sp, lineHeight = 38.sp,
                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(facts(title), color = Soft, fontSize = 15.sp, modifier = Modifier.padding(top = 6.dp))
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { RatingBadges(title.meta) }
            EpisodeBlurb(title, season, focusedEpisode)
        }
        Spacer(Modifier.weight(1f))
        if (title.seasons.size > 1) {
            Row(Modifier.padding(start = Edge, bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                title.seasons.forEachIndexed { index, s ->
                    ActionButton("Сезон ${s.number}", primary = index == seasonIndex) { seasonIndex = index }
                }
            }
        }
        EpisodeStrip(
            title = title,
            season = season,
            startIndex = if (seasonIndex == startSeason) startEpisode else 0,
            watch = watch,
            resumeTick = resumeTick,
            onFocus = { focusedEpisode = it },
            onSelect = { picked = it },
        )
        Spacer(Modifier.height(26.dp))
    }

    val episode = picked ?: focusedEpisode
    val choice = rememberPlayChoice(title.id, episode.sources, watch)
    val progress = remember(choice.source.key, resumeTick) { watch.progress(choice.source.key) }
    PlaySheet(
        visible = picked != null,
        caption = episodeLabel(season, episode),
        heading = episode.name.ifEmpty { title.title },
        choice = choice,
        progress = progress,
        onPlay = { startOver ->
            picked = null
            onPlay(PlayRequest(title, choice.source, season, episode, choice.audioIndex, startOver))
        },
        onClose = { picked = null },
    )
}

/** Index of the season and episode to land on: the unfinished one, else the first. */
private fun whereToContinue(title: Title, watch: WatchStore): Pair<Int, Int> {
    var best: Triple<Int, Int, Long>? = null
    title.seasons.forEachIndexed { s, season ->
        season.episodes.forEachIndexed { e, episode ->
            val latest = episode.sources.mapNotNull { watch.progress(it.key) }.maxByOrNull { it.watchedAt } ?: return@forEachIndexed
            // After a finished episode the next one is where the viewer is.
            val target = if (latest.finished && e + 1 < season.episodes.size) e + 1 else e
            if (best == null || latest.watchedAt > best!!.third) best = Triple(s, target, latest.watchedAt)
        }
    }
    return best?.let { it.first to it.second } ?: (0 to 0)
}

/** What the focused episode is about; falls back to the series synopsis. */
@Composable
private fun EpisodeBlurb(title: Title, season: Season, episode: Episode) {
    AnimatedContent(
        targetState = episode,
        transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(150)) },
        label = "episode",
        modifier = Modifier.padding(top = 18.dp),
    ) { current ->
        Column {
            val heading = listOf(episodeLabel(season, current), current.name).filter { it.isNotEmpty() }.joinToString("  ·  ")
            Text(heading, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val text = current.overview.ifEmpty { title.meta?.overview.orEmpty() }
            if (text.isNotEmpty()) {
                Text(
                    text, color = Soft, fontSize = 15.sp, lineHeight = 21.sp,
                    maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp),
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
    watch: WatchStore,
    resumeTick: Int,
    onFocus: (Episode) -> Unit,
    onSelect: (Episode) -> Unit,
) {
    val start = remember(season.number) { FocusRequester() }
    LaunchedEffect(title.id, season.number) { runCatching { start.requestFocus() } }
    LazyRow(
        state = rememberLazyListState(initialFirstVisibleItemIndex = startIndex),
        contentPadding = PaddingValues(horizontal = Edge, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        itemsIndexed(season.episodes, key = { _, e -> e.number }) { index, episode ->
            val progress = remember(episode, resumeTick) {
                episode.sources.mapNotNull { watch.progress(it.key) }.maxByOrNull { it.watchedAt }
            }
            EpisodeCard(
                title = title,
                episode = episode,
                progress = progress,
                modifier = (if (index == startIndex) Modifier.focusRequester(start) else Modifier)
                    .onFocusChanged { if (it.isFocused) onFocus(episode) },
                onClick = { onSelect(episode) },
            )
        }
    }
}

@Composable
private fun EpisodeCard(title: Title, episode: Episode, progress: Progress?, modifier: Modifier, onClick: () -> Unit) {
    Column(Modifier.width(224.dp)) {
        Card(
            onClick = onClick,
            modifier = modifier.size(width = 224.dp, height = 126.dp),
            shape = CardDefaults.shape(CardShape),
            scale = CardDefaults.scale(focusedScale = 1.06f),
            border = CardDefaults.border(focusedBorder = FocusBorder),
            glow = CardDefaults.glow(focusedGlow = Glow(Color.White.copy(alpha = 0.28f), 14.dp)),
            colors = CardDefaults.colors(containerColor = Surface, focusedContainerColor = Surface),
        ) {
            Box(Modifier.fillMaxSize()) {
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
                        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF2A2D36), Surface))))
                    }
                    Text(
                        episode.number.toString(), color = Color.White.copy(alpha = 0.9f), fontSize = 44.sp,
                        fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.Center),
                    )
                }
                if (progress?.finished == true) {
                    Text(
                        "просмотрено", color = Color.White, fontSize = 11.sp,
                        modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).clip(Pill)
                            .background(Color.Black.copy(alpha = 0.65f)).padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                if (progress?.resumable == true) ProgressLine(progress.fraction, Modifier.align(Alignment.BottomStart))
            }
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
