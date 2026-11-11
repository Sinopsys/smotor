package dev.local.smotor

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ListItem
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.tv.material3.darkColorScheme
import kotlinx.coroutines.delay

private val Background = Color(0xFF101114)
private val Dim = Color(0xFF8D919C)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Box(Modifier.fillMaxSize().background(Background)) {
                    Library(onPlay = ::play)
                }
            }
        }
    }

    private fun play(torrent: Torrent, file: TorrentFile) {
        val subtitles = subtitlesFor(torrent, file)
        startActivity(
            Intent(this, PlayerActivity::class.java)
                .putExtra(PlayerActivity.EXTRA_URL, Api.streamUrl(torrent, file))
                .putExtra(PlayerActivity.EXTRA_TITLE, file.path.substringAfterLast('/').substringBeforeLast('.'))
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
private fun Library(onPlay: (Torrent, TorrentFile) -> Unit) {
    var torrents by remember { mutableStateOf<List<Torrent>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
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

    val open = torrents?.firstOrNull { it.id == openId }
    BackHandler(enabled = open != null) { openId = null }

    Column(Modifier.fillMaxSize().padding(horizontal = 58.dp, vertical = 36.dp)) {
        Text(open?.name ?: "smotor", fontSize = 30.sp, color = Color.White)
        Text(
            text = error ?: if (open != null) "Выбери файл" else "Добавить раздачу: ${Api.baseUrl}",
            fontSize = 15.sp,
            color = if (error != null) Color(0xFFFF7B72) else Dim,
            modifier = Modifier.padding(top = 4.dp, bottom = 20.dp),
        )

        val list = torrents
        when {
            list == null -> if (error == null) Centered("Загрузка…")
            open != null -> FileList(open, onPlay)
            list.isEmpty() -> Centered("Пока пусто. Открой ${Api.baseUrl} на телефоне или компьютере и вставь магнет-ссылку.")
            else -> TorrentList(list) { torrent ->
                val videos = torrent.videos
                when {
                    !torrent.ready || videos.isEmpty() -> Unit
                    videos.size == 1 -> onPlay(torrent, videos.first())
                    else -> openId = torrent.id
                }
            }
        }
    }
}

@Composable
private fun TorrentList(torrents: List<Torrent>, onSelect: (Torrent) -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(torrents, key = { _, t -> t.id }) { index, torrent ->
            ListItem(
                selected = false,
                onClick = { onSelect(torrent) },
                modifier = if (index == 0) Modifier.fillMaxWidth().focusRequester(first) else Modifier.fillMaxWidth(),
                headlineContent = { Text(torrent.name.ifEmpty { torrent.id }) },
                supportingContent = { Text(describe(torrent)) },
            )
        }
    }
}

@Composable
private fun FileList(torrent: Torrent, onPlay: (Torrent, TorrentFile) -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(torrent.id) { runCatching { first.requestFocus() } }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(torrent.videos, key = { _, f -> f.index }) { index, file ->
            ListItem(
                selected = false,
                onClick = { onPlay(torrent, file) },
                modifier = if (index == 0) Modifier.fillMaxWidth().focusRequester(first) else Modifier.fillMaxWidth(),
                headlineContent = { Text(file.path) },
                supportingContent = { Text(formatSize(file.size)) },
            )
        }
    }
}

@Composable
private fun Centered(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, color = Dim, fontSize = 18.sp)
    }
}

private fun describe(t: Torrent): String = when {
    !t.ready -> "Получаю описание раздачи… пиров ${t.peers}"
    t.videos.isEmpty() -> "В раздаче нет видеофайлов"
    else -> buildString {
        append(formatSize(t.size))
        if (t.videos.size > 1) append(" · файлов: ${t.videos.size}")
        append(" · сидов ${t.seeders}")
        if (t.downloadRate > 0) append(" · ${formatSize(t.downloadRate)}/с")
    }
}
