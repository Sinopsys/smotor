package dev.local.smotor

import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.compose.ui.platform.ComposeView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel

/**
 * Full-screen player. Media3 renders video and subtitles; everything the viewer
 * sees and presses is ours: PlayerController decides, PlayerOverlay draws.
 */
@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {
    private lateinit var playerView: PlayerView
    private lateinit var overlayView: ComposeView

    private var player: ExoPlayer? = null
    private var controller: PlayerController? = null
    private var scope: CoroutineScope? = null

    private val positions by lazy { getSharedPreferences("positions", MODE_PRIVATE) }
    private val positionKey by lazy {
        "${intent.getStringExtra(EXTRA_TORRENT_ID)}/${intent.getIntExtra(EXTRA_FILE_INDEX, 0)}"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        playerView = PlayerView(this).apply {
            useController = false
            isFocusable = false
            setBackgroundColor(Color.BLACK)
        }
        overlayView = ComposeView(this)
        setContentView(FrameLayout(this).apply {
            addView(playerView)
            addView(overlayView)
        })
    }

    override fun onStart() {
        super.onStart()
        val url = intent.getStringExtra(EXTRA_URL) ?: return finish()
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()

        val exo = ExoPlayer.Builder(this).build()
        val mainScope = MainScope()
        val preferredAudio = intent.getIntExtra(EXTRA_AUDIO_INDEX, -1).takeIf { it >= 0 }
        val playerController = PlayerController(exo, mainScope, intent.getStringExtra(EXTRA_TORRENT_ID), preferredAudio)
        player = exo
        scope = mainScope
        controller = playerController

        playerView.player = exo
        overlayView.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) { PlayerOverlay(playerController, title) }
        }

        exo.setMediaItem(mediaItem(url))
        val resumeAt = if (intent.getBooleanExtra(EXTRA_START_OVER, false)) 0 else positions.getLong(positionKey, 0)
        if (resumeAt > 0) {
            exo.seekTo(resumeAt)
            playerController.showNotice("Продолжаем с ${formatTime(resumeAt)}")
        }
        exo.playWhenReady = true
        exo.prepare()
    }

    override fun onStop() {
        super.onStop()
        savePosition()
        controller?.release()
        scope?.cancel()
        playerView.player = null
        player?.release()
        controller = null
        scope = null
        player = null
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        controller?.onKey(event) == true || super.dispatchKeyEvent(event)

    private fun mediaItem(url: String): MediaItem {
        val urls = intent.getStringArrayExtra(EXTRA_SUBTITLE_URLS).orEmpty()
        val labels = intent.getStringArrayExtra(EXTRA_SUBTITLE_LABELS).orEmpty()
        val subtitles = urls.mapIndexedNotNull { i, subtitleUrl ->
            val mime = when (subtitleUrl.substringAfterLast('.').lowercase()) {
                "srt" -> MimeTypes.APPLICATION_SUBRIP
                "vtt" -> MimeTypes.TEXT_VTT
                "ass", "ssa" -> MimeTypes.TEXT_SSA
                else -> return@mapIndexedNotNull null
            }
            MediaItem.SubtitleConfiguration.Builder(Uri.parse(subtitleUrl))
                .setMimeType(mime)
                .setLabel(labels.getOrNull(i))
                .build()
        }
        return MediaItem.Builder().setUri(url).setSubtitleConfigurations(subtitles).build()
    }

    /** Remembers where to resume; forgets files that are just started or nearly finished. */
    private fun savePosition() {
        val exo = player ?: return
        val duration = exo.duration
        val position = exo.currentPosition
        if (duration == C.TIME_UNSET || duration <= 0) return
        val worthResuming = position > 30_000 && position < duration * 95 / 100
        positions.edit().apply {
            if (worthResuming) putLong(positionKey, position) else remove(positionKey)
        }.apply()
    }

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_TITLE = "title"
        const val EXTRA_TORRENT_ID = "torrentId"
        const val EXTRA_FILE_INDEX = "fileIndex"
        const val EXTRA_AUDIO_INDEX = "audioIndex"
        const val EXTRA_START_OVER = "startOver"
        const val EXTRA_SUBTITLE_URLS = "subtitleUrls"
        const val EXTRA_SUBTITLE_LABELS = "subtitleLabels"
    }
}
