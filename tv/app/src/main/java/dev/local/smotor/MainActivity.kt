// Copyright (c) 2026 sinopsys. Original project: smotor, https://github.com/Sinopsys/smotor
// Licensed under the GNU AGPL v3; see LICENSE, NOTICE and TRADEMARK.md.

package dev.local.smotor

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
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
    /** When the remote was last touched, on the clock that does not jump. */
    private var lastInput by mutableLongStateOf(SystemClock.elapsedRealtime())
    private var screensaver by mutableStateOf(false)
    /** The key that woke the screensaver; its release is swallowed too. */
    private var wakeKey = KeyEvent.KEYCODE_UNKNOWN

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Library.start(this)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Box(Modifier.fillMaxSize().background(Background)) {
                    App(onPlay = ::play)
                    IdleWatch()
                    AnimatedVisibility(screensaver, enter = fadeIn(tween(900)), exit = fadeOut(tween(300))) { Screensaver() }
                }
            }
        }
    }

    /** False while the player or another app is in front; the screensaver is for this screen only. */
    private var inFront = false

    override fun onResume() {
        super.onResume()
        inFront = true
        screensaver = false
        wakeKey = KeyEvent.KEYCODE_UNKNOWN
        lastInput = SystemClock.elapsedRealtime()
    }

    override fun onPause() {
        inFront = false
        super.onPause()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        lastInput = SystemClock.elapsedRealtime()
        // The first press only wakes the screen; it must not also act on what is under it.
        if (screensaver) {
            screensaver = false
            wakeKey = event.keyCode
            return true
        }
        if (event.keyCode == wakeKey) {
            if (event.action == KeyEvent.ACTION_UP) wakeKey = KeyEvent.KEYCODE_UNKNOWN
            return true
        }
        // Back goes straight to the screens' own handlers. Left to Compose, it
        // first means "leave this focus group": inside a row of cards it moved
        // focus to the row itself and was used up, so the page never closed.
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) onBackPressedDispatcher.onBackPressed()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    /** Starts the screensaver once the remote has rested long enough. */
    @Composable
    private fun IdleWatch() {
        LaunchedEffect(Unit) {
            while (true) {
                delay(5000)
                val idle = SystemClock.elapsedRealtime() - lastInput
                if (inFront && !screensaver && idle > SCREENSAVER_AFTER_MS && Library.titles.orEmpty().any { it.meta?.backdropUrl != null }) {
                    screensaver = true
                }
            }
        }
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
                .putExtra(PlayerActivity.EXTRA_FILE_SIZE, source.size)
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

    private companion object {
        const val SCREENSAVER_AFTER_MS = 3 * 60 * 1000L
    }
}

/** A place the viewer can be in; Back returns to the one before. */
private sealed interface Screen {
    data object Search : Screen
    data class OfTitle(val id: String) : Screen
}

/** Switches between the home screen, search and a title's page. */
@Composable
private fun App(onPlay: (PlayRequest) -> Unit) {
    val stack = remember { mutableStateListOf<Screen>() }
    // Which card the home screen was on, so that Back returns to it.
    var homeFocus by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<Found?>(null) }

    var leaving by remember { mutableStateOf(false) }
    val activity = LocalContext.current as? ComponentActivity

    // Back on the home screen asks first: one press too many must not close the app.
    BackHandler(enabled = found == null) {
        if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex) else leaving = true
    }

    // A second OK while a page is still fading in must not open that page twice,
    // or Back would have to be pressed once for each copy.
    fun open(screen: Screen) {
        if (stack.lastOrNull() != screen) stack.add(screen)
    }

    val titles = Library.titles
    if (titles == null) {
        // Nothing to show yet: either the first answer is on its way, or there is no server.
        if (Library.offline) ServerUnavailable() else HomeLoading()
        return
    }

    // A title that was deleted on the server takes its page with it.
    val top = stack.lastOrNull()?.takeIf { it !is Screen.OfTitle || titles.any { t -> t.id == it.id } }
    AnimatedContent(
        targetState = top,
        transitionSpec = { fadeIn(tween(300)) togetherWith fadeOut(tween(200)) },
        label = "screen",
    ) { screen ->
        when (screen) {
            null -> HomeScreen(
                titles = titles,
                focusKey = homeFocus,
                onFocus = { homeFocus = it },
                onOpen = { open(Screen.OfTitle(it.id)) },
                onPlay = onPlay,
                onSearch = { open(Screen.Search) },
                onFound = { found = it },
            )
            Screen.Search -> SearchScreen(
                titles = titles,
                query = query,
                onQuery = { query = it },
                onOpen = { open(Screen.OfTitle(it.id)) },
                onFound = { found = it },
            )
            is Screen.OfTitle -> titles.firstOrNull { it.id == screen.id }?.let { title ->
                TitleScreen(title, onPlay = onPlay, onOpen = { open(Screen.OfTitle(it)) })
            }
        }
    }

    FoundSheet(found, onClose = { found = null })
    if (leaving) LeaveDialog(onStay = { leaving = false }, onLeave = { activity?.finish() })
}

/** Asks before closing the app. Lives in its own window, so the home screen keeps its place. */
@Composable
private fun LeaveDialog(onStay: () -> Unit, onLeave: () -> Unit) {
    Dialog(onDismissRequest = onStay) {
        val stay = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { stay.requestFocus() } }
        Column(
            Modifier.width(420.dp).clip(RoundedCornerShape(20.dp)).background(Color(0xFF1B1D24)).padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Выйти из smotor?", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            Row(Modifier.padding(top = 22.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ActionButton("Остаться", Modifier.focusRequester(stay), primary = true, onClick = onStay)
                ActionButton("Выйти", onClick = onLeave)
            }
        }
    }
}

/** Shown instead of the app when the server has never answered. */
@Composable
private fun ServerUnavailable() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.width(520.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(12.dp).clip(CircleShape).background(Color(0xFFFF7B72)))
            Text(
                "Сервер недоступен", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 18.dp),
            )
            Text(
                "smotor не отвечает по адресу ${Api.baseUrl}.", color = Soft, fontSize = 16.sp,
                modifier = Modifier.padding(top = 10.dp),
            )
            Text(
                "Проверь, что сервер включён и телевизор в той же сети. Приложение ищет сервер и подключится само, как только он ответит.",
                color = Dim, fontSize = 15.sp, lineHeight = 22.sp, modifier = Modifier.padding(top = 14.dp),
            )
        }
    }
}
