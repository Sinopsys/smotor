// Copyright (c) 2026 sinopsys. Original project: smotor, https://github.com/Sinopsys/smotor
// Licensed under the GNU AGPL v3; see LICENSE, NOTICE and TRADEMARK.md.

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
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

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

    /** Identifies the file in the watch history. */
    private val watchKey by lazy {
        "${intent.getStringExtra(EXTRA_TORRENT_ID)}/${intent.getIntExtra(EXTRA_FILE_INDEX, 0)}"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Library.start(this)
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
        val playerController = PlayerController(
            exo, mainScope, intent.getStringExtra(EXTRA_TORRENT_ID), preferredAudio, intent.getLongExtra(EXTRA_FILE_SIZE, 0),
        )
        player = exo
        scope = mainScope
        controller = playerController

        playerView.player = exo
        overlayView.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) { PlayerOverlay(playerController, title) }
        }

        exo.setMediaItem(mediaItem(url))
        val resumeAt = if (intent.getBooleanExtra(EXTRA_START_OVER, false)) 0 else Library.progress(watchKey)?.positionMs ?: 0
        if (resumeAt > 0) {
            exo.seekTo(resumeAt)
            playerController.showNotice("Продолжаем с ${formatTime(resumeAt)}")
        }
        exo.playWhenReady = true
        exo.prepare()

        // Losing power or the app mid-film should cost seconds of progress, not the evening.
        mainScope.launch {
            while (isActive) {
                delay(SAVE_EVERY_MS)
                if (exo.isPlaying) savePosition()
            }
        }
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

    private fun savePosition() {
        val exo = player ?: return
        val duration = exo.duration
        if (duration == C.TIME_UNSET) return
        Library.reportProgress(watchKey, exo.currentPosition, duration)
    }

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_TITLE = "title"
        const val EXTRA_TORRENT_ID = "torrentId"
        const val EXTRA_FILE_INDEX = "fileIndex"
        const val EXTRA_FILE_SIZE = "fileSize"
        const val EXTRA_AUDIO_INDEX = "audioIndex"
        const val EXTRA_START_OVER = "startOver"
        const val EXTRA_SUBTITLE_URLS = "subtitleUrls"
        const val EXTRA_SUBTITLE_LABELS = "subtitleLabels"
        private const val SAVE_EVERY_MS = 15_000L
    }
}
