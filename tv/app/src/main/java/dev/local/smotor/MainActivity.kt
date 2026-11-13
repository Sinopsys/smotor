package dev.local.smotor

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme
import kotlinx.coroutines.delay

/** What to play and how to start it. */
data class PlayRequest(
    val title: Title,
    val source: Source,
    /** Set for an episode of a series. */
    val season: Season? = null,
    val episode: Episode? = null,
    val audioIndex: Int? = null,
    val startOver: Boolean = false,
)

class MainActivity : ComponentActivity() {
    /** Bumped every time the activity comes back, so screens re-read the watch history. */
    private var resumeTick by mutableIntStateOf(0)
    private val watch by lazy { WatchStore(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Box(Modifier.fillMaxSize().background(Background)) {
                    App(watch, resumeTick, onPlay = ::play)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumeTick++
    }

    private fun play(request: PlayRequest) {
        val source = request.source
        val heading = if (request.season != null && request.episode != null) {
            "${request.title.title}  ·  ${episodeLabel(request.season, request.episode)}"
        } else {
            request.title.title
        }
        startActivity(
            Intent(this, PlayerActivity::class.java)
                .putExtra(PlayerActivity.EXTRA_URL, Api.streamUrl(source.torrentId, source.file))
                .putExtra(PlayerActivity.EXTRA_TITLE, heading)
                .putExtra(PlayerActivity.EXTRA_TORRENT_ID, source.torrentId)
                .putExtra(PlayerActivity.EXTRA_FILE_INDEX, source.file)
                .putExtra(PlayerActivity.EXTRA_AUDIO_INDEX, request.audioIndex ?: -1)
                .putExtra(PlayerActivity.EXTRA_START_OVER, request.startOver)
                // The stream URL has no extension; the fragment tells the player the subtitle format.
                .putExtra(PlayerActivity.EXTRA_SUBTITLE_URLS, source.subtitles.map { Api.streamUrl(source.torrentId, it.file) + "#." + it.ext }.toTypedArray())
                .putExtra(PlayerActivity.EXTRA_SUBTITLE_LABELS, source.subtitles.map { subtitleLabel(it) }.toTypedArray())
        )
    }

    /** A sidecar tagged "ru" reads as "Русский"; anything longer keeps its own text. */
    private fun subtitleLabel(sidecar: Sidecar): String =
        sidecar.tag.takeIf { it.length in 2..3 }?.let(::languageName) ?: sidecar.tag.ifEmpty { "Субтитры" }
}

/** Loads the catalogue, keeps it fresh and switches between the home screen and a title. */
@Composable
private fun App(watch: WatchStore, resumeTick: Int, onPlay: (PlayRequest) -> Unit) {
    var titles by remember { mutableStateOf<List<Title>?>(null) }
    var announcement by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var openId by remember { mutableStateOf<String?>(null) }
    // Which card the home screen was on, so that Back returns to it.
    var homeFocus by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        while (true) {
            try {
                titles = Api.titles()
                announcement = Api.announcement()
                error = null
            } catch (e: Exception) {
                error = "Сервер ${Api.baseUrl} не отвечает"
            }
            delay(3000)
        }
    }

    val open = titles?.firstOrNull { it.id == openId }
    BackHandler(enabled = open != null) { openId = null }

    AnimatedContent(
        targetState = open?.id,
        transitionSpec = { fadeIn(tween(300)) togetherWith fadeOut(tween(200)) },
        label = "screen",
    ) { id ->
        val title = titles?.firstOrNull { it.id == id }
        if (title != null) {
            TitleScreen(title, watch, resumeTick, onPlay)
        } else {
            HomeScreen(
                titles = titles,
                announcement = announcement,
                error = error,
                watch = watch,
                resumeTick = resumeTick,
                focusKey = homeFocus,
                onFocus = { homeFocus = it },
                onOpen = { openId = it.id },
                onPlay = onPlay,
            )
        }
    }
}
