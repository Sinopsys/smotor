package dev.local.smotor

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.tv.material3.darkColorScheme
import coil.compose.AsyncImage
import kotlinx.coroutines.delay

internal val Background = Color(0xFF0B0C0F)
internal val Accent = Color(0xFFF5B83D)
internal val Soft = Color.White.copy(alpha = 0.72f)
internal val Dim = Color.White.copy(alpha = 0.5f)
internal val Edge = 48.dp
internal val CardShape = RoundedCornerShape(10.dp)

class MainActivity : ComponentActivity() {
    /** Bumped every time the activity comes back, so screens re-read saved positions. */
    private var resumeTick by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Box(Modifier.fillMaxSize().background(Background)) {
                    Home(resumeTick, onPlay = ::play)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumeTick++
    }

    private fun play(request: PlayRequest) {
        val (torrent, file) = request
        val subtitles = subtitlesFor(torrent, file)
        // A single-film torrent is known by its catalogue title; an episode by its file name.
        val title = if (torrent.videos.size == 1) torrent.title else "${torrent.title} · ${episodeName(file)}"
        startActivity(
            Intent(this, PlayerActivity::class.java)
                .putExtra(PlayerActivity.EXTRA_URL, Api.streamUrl(torrent, file))
                .putExtra(PlayerActivity.EXTRA_TITLE, title)
                .putExtra(PlayerActivity.EXTRA_TORRENT_ID, torrent.id)
                .putExtra(PlayerActivity.EXTRA_FILE_INDEX, file.index)
                .putExtra(PlayerActivity.EXTRA_AUDIO_INDEX, request.audioIndex ?: -1)
                .putExtra(PlayerActivity.EXTRA_START_OVER, request.startOver)
                .putExtra(PlayerActivity.EXTRA_SUBTITLE_URLS, subtitles.map { Api.streamUrl(torrent, it) + "#." + it.extension }.toTypedArray())
                .putExtra(PlayerActivity.EXTRA_SUBTITLE_LABELS, subtitles.map { subtitleLabel(it, file) }.toTypedArray())
        )
    }
}

/** What to play and how to start it. */
data class PlayRequest(
    val torrent: Torrent,
    val file: TorrentFile,
    val audioIndex: Int? = null,
    val startOver: Boolean = false,
)

private val subtitleExtensions = setOf("srt", "vtt", "ass", "ssa")

private val TorrentFile.extension: String get() = path.substringAfterLast('.', "").lowercase()
internal val TorrentFile.baseName: String get() = path.substringAfterLast('/').substringBeforeLast('.')

/**
 * Subtitle files that belong to a video: named after it ("Film.ru.srt" next to
 * "Film.mkv"), or every subtitle file when the torrent has a single video.
 */
private fun subtitlesFor(torrent: Torrent, video: TorrentFile): List<TorrentFile> {
    val all = torrent.files.filter { it.extension in subtitleExtensions }
    val named = all.filter { it.baseName.startsWith(video.baseName, ignoreCase = true) }
    return if (named.isEmpty() && torrent.videos.size == 1) all else named
}

/** "Film.ru.srt" for "Film.mkv" becomes "Русский"; anything unrecognised keeps its file name. */
private fun subtitleLabel(subtitle: TorrentFile, video: TorrentFile): String {
    val tag = subtitle.baseName.removePrefix(video.baseName).trim('.', ' ', '_', '-')
    if (tag.length in 2..3) {
        val name = java.util.Locale.forLanguageTag(tag).getDisplayLanguage(java.util.Locale("ru"))
        if (name.isNotEmpty() && !name.equals(tag, ignoreCase = true)) {
            return name.replaceFirstChar { it.titlecase(java.util.Locale("ru")) }
        }
    }
    return tag.ifEmpty { subtitle.baseName }
}

@Composable
private fun Home(resumeTick: Int, onPlay: (PlayRequest) -> Unit) {
    var torrents by remember { mutableStateOf<List<Torrent>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var focusedId by remember { mutableStateOf<String?>(null) }
    // Id of the torrent whose details screen is open, if any.
    var openId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        while (true) {
            try {
                torrents = Api.torrents()
                error = null
            } catch (e: Exception) {
                error = "Сервер ${Api.baseUrl} не отвечает"
            }
            delay(2000)
        }
    }

    val list = torrents
    val focused = list?.firstOrNull { it.id == focusedId } ?: list?.firstOrNull()
    val open = list?.firstOrNull { it.id == openId }
    BackHandler(enabled = open != null) { openId = null }

    Box(Modifier.fillMaxSize()) {
        Backdrop((open ?: focused)?.meta?.backdropUrl)

        Column(Modifier.fillMaxSize()) {
            Header(error)
            when {
                list == null -> Message(if (error == null) "Загрузка…" else "")
                list.isEmpty() -> Message("Пока пусто.\nОткрой ${Api.baseUrl} на телефоне или компьютере и вставь магнет-ссылку.")
                open != null -> DetailsScreen(open, resumeTick, onPlay)
                else -> {
                    Spacer(Modifier.weight(1f))
                    focused?.let { Summary(it) }
                    Spacer(Modifier.height(22.dp))
                    Carousel(
                        torrents = list,
                        focusId = focused?.id,
                        onFocus = { focusedId = it.id },
                        onSelect = { if (it.ready && it.videos.isNotEmpty()) openId = it.id },
                    )
                    Spacer(Modifier.height(18.dp))
                }
            }
        }
    }
}

/** Full-screen artwork of the focused title, darkened where text sits on it. */
@Composable
internal fun Backdrop(url: String?) {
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
            Brush.horizontalGradient(0f to Background.copy(alpha = 0.92f), 0.45f to Background.copy(alpha = 0.55f), 1f to Color.Transparent)
        )
    )
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(0f to Background.copy(alpha = 0.55f), 0.25f to Color.Transparent, 0.5f to Background.copy(alpha = 0.35f), 1f to Background)
        )
    )
}

@Composable
private fun Header(error: String?) {
    Row(
        Modifier.fillMaxWidth().padding(start = Edge, end = Edge, top = 30.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(9.dp).clip(CircleShape).background(Accent))
        Text(
            "smotor", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 9.dp),
        )
        Spacer(Modifier.weight(1f))
        if (error != null) Text(error, color = Color(0xFFFF7B72), fontSize = 14.sp)
    }
}

/** Title, facts and synopsis of whatever the carousel is pointing at. */
@Composable
private fun Summary(torrent: Torrent) {
    AnimatedContent(
        targetState = torrent.id,
        transitionSpec = { fadeIn(tween(350)) togetherWith fadeOut(tween(200)) },
        label = "details",
        modifier = Modifier.padding(start = Edge),
    ) { _ ->
        Column(Modifier.width(470.dp)) {
            Text(
                torrent.title, color = Color.White, fontSize = 38.sp, lineHeight = 42.sp,
                fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Text(
                facts(torrent), color = Soft, fontSize = 15.sp,
                modifier = Modifier.padding(top = 8.dp),
            )
            val overview = torrent.meta?.overview.orEmpty()
            if (overview.isNotEmpty()) {
                Text(
                    overview, color = Soft, fontSize = 15.sp, lineHeight = 21.sp,
                    maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun Carousel(torrents: List<Torrent>, focusId: String?, onFocus: (Torrent) -> Unit, onSelect: (Torrent) -> Unit) {
    // Focus starts on the card the viewer was last on, so coming back from a title lands where they left.
    val startIndex = remember { torrents.indexOfFirst { it.id == focusId }.coerceAtLeast(0) }
    val start = remember { FocusRequester() }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = startIndex)
    LaunchedEffect(Unit) { runCatching { start.requestFocus() } }
    Text(
        "Мои раздачи", color = Dim, fontSize = 14.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(start = Edge),
    )
    LazyRow(
        state = listState,
        // Vertical padding leaves room for the focused card to grow.
        contentPadding = PaddingValues(horizontal = Edge, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        itemsIndexed(torrents, key = { _, t -> t.id }) { index, torrent ->
            PosterCard(
                torrent = torrent,
                onClick = { onSelect(torrent) },
                modifier = (if (index == startIndex) Modifier.focusRequester(start) else Modifier)
                    .onFocusChanged { if (it.isFocused) onFocus(torrent) },
            )
        }
    }
}

@Composable
private fun PosterCard(torrent: Torrent, onClick: () -> Unit, modifier: Modifier) {
    Card(
        onClick = onClick,
        modifier = modifier.size(width = 112.dp, height = 168.dp),
        shape = CardDefaults.shape(CardShape),
        scale = CardDefaults.scale(focusedScale = 1.1f),
        border = CardDefaults.border(focusedBorder = Border(BorderStroke(2.dp, Color.White), shape = CardShape)),
        glow = CardDefaults.glow(focusedGlow = Glow(Color.White.copy(alpha = 0.28f), 14.dp)),
        colors = CardDefaults.colors(containerColor = Color(0xFF1B1D23), focusedContainerColor = Color(0xFF1B1D23)),
    ) {
        Box(Modifier.fillMaxSize()) {
            val poster = torrent.meta?.posterUrl
            if (poster != null) {
                AsyncImage(
                    model = poster, contentDescription = torrent.title,
                    contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                )
            } else {
                // No artwork: the name itself is the poster.
                Text(
                    torrent.title, color = Color.White, fontSize = 14.sp, lineHeight = 18.sp,
                    fontWeight = FontWeight.Medium, maxLines = 6, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.BottomStart).padding(10.dp),
                )
            }
            if (!torrent.ready) {
                Text(
                    "ищу раздачу…", color = Color.White, fontSize = 11.sp,
                    modifier = Modifier.align(Alignment.TopStart).padding(6.dp).clip(RoundedCornerShape(50))
                        .background(Color.Black.copy(alpha = 0.65f)).padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
    }
}

@Composable
private fun Message(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, color = Soft, fontSize = 18.sp, lineHeight = 26.sp)
    }
}

/** "2010 · 1 ч 28 мин · фэнтези, приключения" */
internal fun facts(t: Torrent): String = buildList {
    val meta = t.meta
    meta?.year?.takeIf { it > 0 }?.let { add(it.toString()) }
    meta?.runtimeMinutes?.takeIf { it > 0 }?.let { add(formatRuntime(it)) }
    meta?.genres?.take(2)?.takeIf { it.isNotEmpty() }?.let { add(it.joinToString(", ")) }
    when {
        !t.ready -> add("получаю описание раздачи…")
        t.videos.isEmpty() -> add("в раздаче нет видео")
        t.videos.size > 1 -> add("файлов: ${t.videos.size}")
    }
    if (meta == null && t.ready) add(formatSize(t.size))
}.joinToString("  ·  ")

internal fun formatRuntime(minutes: Int): String = when {
    minutes < 60 -> "$minutes мин"
    minutes % 60 == 0 -> "${minutes / 60} ч"
    else -> "${minutes / 60} ч ${minutes % 60} мин"
}
