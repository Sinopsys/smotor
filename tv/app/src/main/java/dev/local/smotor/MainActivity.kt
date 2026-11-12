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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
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
import androidx.tv.material3.ListItem
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.tv.material3.darkColorScheme
import coil.compose.AsyncImage
import kotlinx.coroutines.delay

private val Background = Color(0xFF0B0C0F)
private val Accent = Color(0xFFF5B83D)
private val Soft = Color.White.copy(alpha = 0.72f)
private val Dim = Color.White.copy(alpha = 0.5f)
private val Edge = 48.dp
private val CardShape = RoundedCornerShape(10.dp)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Box(Modifier.fillMaxSize().background(Background)) {
                    Home(onPlay = ::play)
                }
            }
        }
    }

    private fun play(torrent: Torrent, file: TorrentFile) {
        val subtitles = subtitlesFor(torrent, file)
        // A single-film torrent is known by its catalogue title; an episode by its file name.
        val title = if (torrent.videos.size == 1) torrent.title else file.baseName
        startActivity(
            Intent(this, PlayerActivity::class.java)
                .putExtra(PlayerActivity.EXTRA_URL, Api.streamUrl(torrent, file))
                .putExtra(PlayerActivity.EXTRA_TITLE, title)
                .putExtra(PlayerActivity.EXTRA_TORRENT_ID, torrent.id)
                .putExtra(PlayerActivity.EXTRA_FILE_INDEX, file.index)
                .putExtra(PlayerActivity.EXTRA_SUBTITLE_URLS, subtitles.map { Api.streamUrl(torrent, it) + "#." + it.extension }.toTypedArray())
                .putExtra(PlayerActivity.EXTRA_SUBTITLE_LABELS, subtitles.map { subtitleLabel(it, file) }.toTypedArray())
        )
    }
}

private val subtitleExtensions = setOf("srt", "vtt", "ass", "ssa")

private val TorrentFile.extension: String get() = path.substringAfterLast('.', "").lowercase()
private val TorrentFile.baseName: String get() = path.substringAfterLast('/').substringBeforeLast('.')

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
private fun Home(onPlay: (Torrent, TorrentFile) -> Unit) {
    var torrents by remember { mutableStateOf<List<Torrent>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var focusedId by remember { mutableStateOf<String?>(null) }
    // Id of the torrent whose file list is open, if any.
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
        Backdrop(focused?.meta?.backdropUrl)

        Column(Modifier.fillMaxSize()) {
            Header(error)
            when {
                list == null -> Message(if (error == null) "Загрузка…" else "")
                list.isEmpty() -> Message("Пока пусто.\nОткрой ${Api.baseUrl} на телефоне или компьютере и вставь магнет-ссылку.")
                open != null -> Episodes(open, onPlay)
                else -> {
                    Spacer(Modifier.weight(1f))
                    focused?.let { Details(it) }
                    Spacer(Modifier.height(22.dp))
                    Carousel(
                        torrents = list,
                        onFocus = { focusedId = it.id },
                        onSelect = { torrent ->
                            val videos = torrent.videos
                            when {
                                !torrent.ready || videos.isEmpty() -> Unit
                                videos.size == 1 -> onPlay(torrent, videos.first())
                                else -> openId = torrent.id
                            }
                        },
                    )
                    Spacer(Modifier.height(18.dp))
                }
            }
        }
    }
}

/** Full-screen artwork of the focused title, darkened where text sits on it. */
@Composable
private fun Backdrop(url: String?) {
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
private fun Details(torrent: Torrent) {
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
private fun Carousel(torrents: List<Torrent>, onFocus: (Torrent) -> Unit, onSelect: (Torrent) -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    Text(
        "Мои раздачи", color = Dim, fontSize = 14.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(start = Edge),
    )
    LazyRow(
        // Vertical padding leaves room for the focused card to grow.
        contentPadding = PaddingValues(horizontal = Edge, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        itemsIndexed(torrents, key = { _, t -> t.id }) { index, torrent ->
            PosterCard(
                torrent = torrent,
                onClick = { onSelect(torrent) },
                modifier = (if (index == 0) Modifier.focusRequester(first) else Modifier)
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

/** File list of a torrent with several videos (a series, a collection). */
@Composable
private fun Episodes(torrent: Torrent, onPlay: (Torrent, TorrentFile) -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(torrent.id) { runCatching { first.requestFocus() } }
    Column(Modifier.fillMaxSize().padding(start = Edge, end = Edge, top = 26.dp)) {
        Text(torrent.title, color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(facts(torrent), color = Soft, fontSize = 15.sp, modifier = Modifier.padding(top = 6.dp, bottom = 16.dp))
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(bottom = 30.dp),
            modifier = Modifier.width(620.dp),
        ) {
            itemsIndexed(torrent.videos, key = { _, f -> f.index }) { index, file ->
                ListItem(
                    selected = false,
                    onClick = { onPlay(torrent, file) },
                    modifier = if (index == 0) Modifier.focusRequester(first) else Modifier,
                    headlineContent = { Text(file.baseName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(formatSize(file.size)) },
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

private fun facts(t: Torrent): String = buildList {
    t.meta?.year?.takeIf { it > 0 }?.let { add(it.toString()) }
    t.meta?.rating?.takeIf { it > 0 }?.let { add("★ %.1f".format(it)) }
    when {
        !t.ready -> add("получаю описание раздачи…")
        t.videos.isEmpty() -> add("в раздаче нет видео")
        else -> {
            if (t.videos.size > 1) add("файлов: ${t.videos.size}")
            add(formatSize(t.size))
            // Swarm numbers only mean something while the torrent is actually being read.
            if (t.downloadRate > 0) add("${formatSize(t.downloadRate)}/с · сидов ${t.seeders}")
        }
    }
}.joinToString("  ·  ")
