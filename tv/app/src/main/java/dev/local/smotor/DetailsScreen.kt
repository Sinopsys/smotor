package dev.local.smotor

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ListItem
import androidx.tv.material3.Text
import java.util.Locale

/** Loading state of a file's track list. */
private sealed interface Tracks {
    data object Loading : Tracks
    data object Failed : Tracks
    data class Ready(val info: MediaInfo) : Tracks
}

/**
 * Everything about one title before playing it: what it is, how good it is,
 * what the file is like, which audio track to watch with.
 */
@Composable
fun DetailsScreen(torrent: Torrent, resumeTick: Int, onPlay: (PlayRequest) -> Unit) {
    val videos = torrent.videos
    val single = videos.singleOrNull()

    Box(Modifier.fillMaxSize()) {
        if (single != null) {
            FilmDetails(torrent, single, resumeTick, onPlay)
        } else {
            SeriesDetails(torrent, videos, resumeTick, onPlay)
        }
    }
}

@Composable
private fun FilmDetails(torrent: Torrent, file: TorrentFile, resumeTick: Int, onPlay: (PlayRequest) -> Unit) {
    var tracks by remember(torrent.id, file.index) { mutableStateOf<Tracks>(Tracks.Loading) }
    LaunchedEffect(torrent.id, file.index) {
        tracks = try {
            Tracks.Ready(Api.media(torrent.id, file.index))
        } catch (e: Exception) {
            Tracks.Failed
        }
    }
    val info = (tracks as? Tracks.Ready)?.info
    // null until the viewer picks one: then the file's own default plays.
    var audioChoice by remember(torrent.id, file.index) { mutableStateOf<Int?>(null) }
    var choosingAudio by remember { mutableStateOf(false) }
    val resumeAt = savedPosition(torrent, file, resumeTick)

    val playButton = remember { FocusRequester() }
    LaunchedEffect(torrent.id) { runCatching { playButton.requestFocus() } }
    BackHandler(enabled = choosingAudio) { choosingAudio = false }

    Column(
        Modifier.fillMaxHeight().padding(start = Edge, bottom = 44.dp).width(560.dp)
            // While the audio list is open the remote belongs to it alone.
            .focusProperties { canFocus = !choosingAudio },
        verticalArrangement = Arrangement.Bottom,
    ) {
        TitleBlock(torrent, info, overviewLines = 5)
        Spacer(Modifier.height(22.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            ActionButton(
                text = if (resumeAt > 0) "▶  Продолжить с ${formatTime(resumeAt)}" else "▶  Смотреть",
                modifier = Modifier.focusRequester(playButton),
            ) { onPlay(PlayRequest(torrent, file, audioChoice)) }
            if (resumeAt > 0) {
                ActionButton("С начала") { onPlay(PlayRequest(torrent, file, audioChoice, startOver = true)) }
            }
            if (info != null && info.audio.size > 1) {
                val current = info.audio.firstOrNull { it.index == audioChoice }
                    ?: info.audio.firstOrNull { it.default } ?: info.audio.first()
                ActionButton("Озвучка: ${audioName(current)}") { choosingAudio = true }
            }
        }
        Text(
            text = when (tracks) {
                Tracks.Loading -> "Читаю дорожки из раздачи…"
                Tracks.Failed -> "Не удалось прочитать дорожки — озвучку можно выбрать в плеере"
                is Tracks.Ready -> ""
            },
            color = Dim, fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp).height(18.dp),
        )
    }

    AudioPanel(
        visible = choosingAudio,
        tracks = info?.audio.orEmpty(),
        selected = audioChoice ?: info?.audio?.firstOrNull { it.default }?.index ?: 0,
        onSelect = {
            audioChoice = it
            choosingAudio = false
        },
    )
}

@Composable
private fun SeriesDetails(torrent: Torrent, videos: List<TorrentFile>, resumeTick: Int, onPlay: (PlayRequest) -> Unit) {
    // Episodes of one release share their track layout, so the first one speaks for all.
    var audio by remember(torrent.id) { mutableStateOf(emptyList<AudioTrack>()) }
    LaunchedEffect(torrent.id) {
        audio = try {
            Api.media(torrent.id, videos.first().index).audio
        } catch (e: Exception) {
            emptyList()
        }
    }
    var audioChoice by remember(torrent.id) { mutableStateOf<Int?>(null) }
    var choosingAudio by remember { mutableStateOf(false) }
    BackHandler(enabled = choosingAudio) { choosingAudio = false }

    val first = remember { FocusRequester() }
    LaunchedEffect(torrent.id) { runCatching { first.requestFocus() } }
    Row(
        Modifier.fillMaxSize().padding(start = Edge, end = Edge, bottom = 30.dp)
            .focusProperties { canFocus = !choosingAudio }
    ) {
        Column(Modifier.width(400.dp).fillMaxHeight(), verticalArrangement = Arrangement.Bottom) {
            TitleBlock(torrent, info = null, overviewLines = 5)
            if (audio.size > 1) {
                val current = audio.firstOrNull { it.index == audioChoice } ?: audio.firstOrNull { it.default } ?: audio.first()
                Spacer(Modifier.height(18.dp))
                ActionButton("Озвучка: ${audioName(current)}") { choosingAudio = true }
            }
            Spacer(Modifier.height(14.dp))
        }
        Spacer(Modifier.width(40.dp))
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(top = 20.dp, bottom = 10.dp),
            modifier = Modifier.weight(1f).fillMaxHeight(),
        ) {
            itemsIndexed(videos, key = { _, f -> f.index }) { index, file ->
                val resumeAt = savedPosition(torrent, file, resumeTick)
                ListItem(
                    selected = false,
                    onClick = { onPlay(PlayRequest(torrent, file, audioChoice)) },
                    modifier = if (index == 0) Modifier.focusRequester(first) else Modifier,
                    headlineContent = { Text(episodeName(file), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        Text(if (resumeAt > 0) "остановлено на ${formatTime(resumeAt)}  ·  ${formatSize(file.size)}" else formatSize(file.size))
                    },
                )
            }
        }
    }

    AudioPanel(
        visible = choosingAudio,
        tracks = audio,
        selected = audioChoice ?: audio.firstOrNull { it.default }?.index ?: 0,
        onSelect = {
            audioChoice = it
            choosingAudio = false
        },
    )
}

private val episodeTag = Regex("""[Ss](\d{1,2})[ ._-]?[Ee](\d{1,3})""")

/** "Show.S01E05.720p-GROUP" reads as "Сезон 1 · Серия 5"; other names stay as they are. */
internal fun episodeName(file: TorrentFile): String {
    val match = episodeTag.find(file.baseName) ?: return file.baseName
    val (season, episode) = match.destructured
    return "Сезон ${season.toInt()} · Серия ${episode.toInt()}"
}

@Composable
private fun TitleBlock(torrent: Torrent, info: MediaInfo?, overviewLines: Int) {
    Text(
        torrent.title, color = Color.White, fontSize = 40.sp, lineHeight = 44.sp,
        fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
    )
    Text(facts(torrent), color = Soft, fontSize = 15.sp, modifier = Modifier.padding(top = 8.dp))

    val badges = ratingBadges(torrent.meta) + techBadges(info)
    if (badges.isNotEmpty()) {
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            badges.forEach { Badge(it) }
        }
    }
    val overview = torrent.meta?.overview.orEmpty()
    if (overview.isNotEmpty()) {
        Text(
            overview, color = Soft, fontSize = 15.sp, lineHeight = 21.sp,
            maxLines = overviewLines, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 14.dp),
        )
    }
}

private data class BadgeText(val label: String, val value: String)

@Composable
private fun Badge(badge: BadgeText) {
    Row(
        Modifier.border(1.dp, Color.White.copy(alpha = 0.3f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (badge.label.isNotEmpty()) {
            Text(badge.label, color = Dim, fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(end = 5.dp))
        }
        Text(badge.value, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

private fun ratingBadges(meta: Meta?): List<BadgeText> = buildList {
    if (meta == null) return@buildList
    if (meta.imdbRating > 0) add(BadgeText("IMDb", "%.1f".format(meta.imdbRating)))
    if (meta.rottenTomatoes > 0) add(BadgeText("RT", "${meta.rottenTomatoes}%"))
    if (meta.rating > 0) add(BadgeText("TMDB", "%.1f".format(meta.rating)))
}

private fun techBadges(info: MediaInfo?): List<BadgeText> = buildList {
    val video = info?.video ?: return@buildList
    add(BadgeText("", resolutionName(video)))
    if (video.hdr) add(BadgeText("", "HDR"))
    add(BadgeText("", codecName(video.codec)))
}

private fun resolutionName(v: VideoInfo): String = when {
    v.width >= 3800 || v.height >= 2000 -> "4K"
    v.width >= 1900 || v.height >= 1000 -> "1080p"
    v.width >= 1260 || v.height >= 700 -> "720p"
    else -> "SD"
}

private fun codecName(codec: String): String = when (codec.lowercase()) {
    "hevc", "h265" -> "HEVC"
    "h264", "avc" -> "H.264"
    "mpeg4" -> "MPEG-4"
    "ac3" -> "AC3"
    "eac3" -> "E-AC3"
    else -> codec.uppercase()
}

/** "Русский · 5.1 · AC3": the track's own title when it has one, else its language. */
private fun audioName(track: AudioTrack): String {
    val name = track.title.ifEmpty { languageName(track.language) ?: "Дорожка ${track.index + 1}" }
    val channels = when (track.channels) {
        1 -> "моно"
        2 -> "стерео"
        6 -> "5.1"
        8 -> "7.1"
        else -> null
    }
    return listOfNotNull(name, channels, codecName(track.codec).takeIf { it.isNotEmpty() }).joinToString(" · ")
}

private fun languageName(code: String): String? {
    if (code.isEmpty()) return null
    val russian = Locale("ru")
    val name = Locale.forLanguageTag(code).getDisplayLanguage(russian)
    return name.takeIf { it.isNotEmpty() && !it.equals(code, ignoreCase = true) }
        ?.replaceFirstChar { it.titlecase(russian) }
        ?: code.uppercase()
}

@Composable
private fun savedPosition(torrent: Torrent, file: TorrentFile, resumeTick: Int): Long {
    val context = LocalContext.current
    // Re-read whenever the player was left: that is when the position changes.
    return remember(torrent.id, file.index, resumeTick) {
        context.getSharedPreferences("positions", Context.MODE_PRIVATE).getLong("${torrent.id}/${file.index}", 0)
    }
}

@Composable
private fun ActionButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = modifier.height(46.dp),
        shape = ButtonDefaults.shape(RoundedCornerShape(50)),
        scale = ButtonDefaults.scale(focusedScale = 1.06f),
        colors = ButtonDefaults.colors(
            containerColor = Color.White.copy(alpha = 0.16f), contentColor = Color.White,
            focusedContainerColor = Color.White, focusedContentColor = Color(0xFF111111),
        ),
        contentPadding = PaddingValues(horizontal = 24.dp),
    ) {
        Text(text, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun AudioPanel(visible: Boolean, tracks: List<AudioTrack>, selected: Int, onSelect: (Int) -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(260)) + slideInHorizontally(tween(260)) { it / 3 },
            exit = fadeOut(tween(260)) + slideOutHorizontally(tween(260)) { it / 3 },
        ) {
            val current = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { current.requestFocus() } }
            Box(
                Modifier.fillMaxHeight().width(440.dp)
                    .background(Brush.horizontalGradient(0f to Color.Transparent, 0.24f to Color.Black.copy(alpha = 0.93f), 1f to Color.Black.copy(alpha = 0.97f)))
                    .padding(start = 110.dp, end = Edge, top = 44.dp)
            ) {
                Column {
                    Text("Озвучка", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(18.dp))
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(bottom = 30.dp)) {
                        itemsIndexed(tracks, key = { _, t -> t.index }) { _, track ->
                            ListItem(
                                selected = false,
                                onClick = { onSelect(track.index) },
                                modifier = if (track.index == selected) Modifier.focusRequester(current) else Modifier,
                                leadingContent = {
                                    Box(
                                        Modifier.size(8.dp).clip(CircleShape)
                                            .background(if (track.index == selected) Accent else Color.Transparent)
                                    )
                                },
                                headlineContent = { Text(audioName(track), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                }
            }
        }
    }
}
