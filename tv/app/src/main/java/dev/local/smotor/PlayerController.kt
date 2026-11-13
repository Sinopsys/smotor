package dev.local.smotor

import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

/** Where the remote's focus is while the controls are on screen. */
enum class Zone { Main, Buttons }

enum class ControlButton(val label: String) { Play(""), Audio("Звук"), Subtitles("Субтитры") }

enum class PanelKind(val title: String) { Audio("Звук"), Subtitles("Субтитры") }

data class TrackOption(val label: String, val selected: Boolean, val select: () -> Unit)

data class SeekFlash(val forward: Boolean, val seconds: Int)

data class PlayFlash(val playing: Boolean, val token: Int)

/**
 * All player behaviour that is not drawing: what each remote key does, when the
 * controls hide, how repeated seeks add up. The overlay only renders this state.
 */
@OptIn(UnstableApi::class)
class PlayerController(
    private val player: ExoPlayer,
    private val scope: CoroutineScope,
    private val torrentId: String?,
    /** Audio track picked before playback (counted among audio tracks), if any. */
    private val preferredAudio: Int?,
) : Player.Listener {

    var controlsVisible by mutableStateOf(false); private set
    var zone by mutableStateOf(Zone.Main); private set
    var buttons by mutableStateOf(listOf(ControlButton.Play)); private set
    var buttonIndex by mutableIntStateOf(0); private set

    var panel by mutableStateOf<PanelKind?>(null); private set
    var panelOptions by mutableStateOf(emptyList<TrackOption>()); private set
    var panelIndex by mutableIntStateOf(0); private set

    var positionMs by mutableLongStateOf(0); private set
    var bufferedMs by mutableLongStateOf(0); private set
    var durationMs by mutableLongStateOf(0); private set
    var playing by mutableStateOf(true); private set
    var buffering by mutableStateOf(true); private set
    var bufferingInfo by mutableStateOf<String?>(null); private set

    var seekFlash by mutableStateOf<SeekFlash?>(null); private set
    var playFlash by mutableStateOf<PlayFlash?>(null); private set
    var notice by mutableStateOf<String?>(null); private set
    var error by mutableStateOf<String?>(null); private set

    /** Target of seeks that were pressed but not yet sent to the player. */
    private var pendingSeekMs: Long? = null
    private var hideJob: Job? = null
    private var seekJob: Job? = null
    private var flashJob: Job? = null
    private var noticeJob: Job? = null
    private var backConsumed = false
    private var preferredAudioApplied = false
    private var flashToken = 0

    init {
        player.addListener(this)
        scope.launch {
            while (isActive) {
                durationMs = player.duration.takeIf { it != C.TIME_UNSET } ?: 0
                bufferedMs = player.bufferedPosition
                if (pendingSeekMs == null) positionMs = player.currentPosition
                delay(250)
            }
        }
        scope.launch {
            while (isActive) {
                bufferingInfo = if (buffering && torrentId != null) swarmInfo() else null
                delay(1500)
            }
        }
    }

    fun release() {
        player.removeListener(this)
    }

    fun showNotice(text: String) {
        notice = text
        noticeJob?.cancel()
        noticeJob = scope.launch {
            delay(3500)
            notice = null
        }
    }

    // ---- remote keys ----

    /** Returns true when the key was handled here. */
    fun onKey(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        val first = down && event.repeatCount == 0
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                if (first) ok()

            KeyEvent.KEYCODE_DPAD_LEFT -> if (down) horizontal(forward = false, event.repeatCount)
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) horizontal(forward = true, event.repeatCount)
            KeyEvent.KEYCODE_DPAD_UP -> if (down) vertical(up = true)
            KeyEvent.KEYCODE_DPAD_DOWN -> if (down) vertical(up = false)

            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (first) togglePlay()
            KeyEvent.KEYCODE_MEDIA_PLAY -> if (first && !player.playWhenReady) togglePlay()
            KeyEvent.KEYCODE_MEDIA_PAUSE -> if (first && player.playWhenReady) togglePlay()
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> if (down) seekBy(forward = true, event.repeatCount)
            KeyEvent.KEYCODE_MEDIA_REWIND -> if (down) seekBy(forward = false, event.repeatCount)

            KeyEvent.KEYCODE_BACK -> {
                // Back closes one layer at a time; with nothing open it leaves the player.
                if (first) {
                    backConsumed = panel != null || controlsVisible
                    if (panel != null) closePanel() else if (controlsVisible) hideControls()
                }
                return backConsumed
            }

            else -> return false
        }
        return true
    }

    private fun ok() {
        val open = panel
        when {
            open != null -> {
                panelOptions.getOrNull(panelIndex)?.select?.invoke()
                closePanel()
            }
            !controlsVisible -> showControls()
            zone == Zone.Main -> {
                togglePlay()
                restartHideTimer()
            }
            else -> when (buttons.getOrNull(buttonIndex)) {
                ControlButton.Play -> {
                    togglePlay()
                    restartHideTimer()
                }
                ControlButton.Audio -> openPanel(PanelKind.Audio)
                ControlButton.Subtitles -> openPanel(PanelKind.Subtitles)
                null -> Unit
            }
        }
    }

    private fun horizontal(forward: Boolean, repeat: Int) {
        when {
            panel != null -> if (!forward && repeat == 0) closePanel()
            controlsVisible && zone == Zone.Buttons -> {
                buttonIndex = (buttonIndex + if (forward) 1 else -1).coerceIn(0, buttons.lastIndex)
                restartHideTimer()
            }
            else -> {
                seekBy(forward, repeat)
                if (controlsVisible) restartHideTimer()
            }
        }
    }

    private fun vertical(up: Boolean) {
        when {
            panel != null ->
                panelIndex = (panelIndex + if (up) -1 else 1).coerceIn(0, (panelOptions.size - 1).coerceAtLeast(0))
            !controlsVisible -> showControls()
            else -> {
                if (up) {
                    zone = Zone.Main
                } else {
                    if (zone == Zone.Main) buttonIndex = 0
                    zone = Zone.Buttons
                }
                restartHideTimer()
            }
        }
    }

    // ---- controls visibility ----

    private fun showControls() {
        zone = Zone.Main
        controlsVisible = true
        restartHideTimer()
    }

    private fun hideControls() {
        hideJob?.cancel()
        controlsVisible = false
    }

    private fun restartHideTimer() {
        hideJob?.cancel()
        hideJob = scope.launch {
            delay(CONTROLS_TIMEOUT_MS)
            if (panel == null) controlsVisible = false
        }
    }

    // ---- playback ----

    private fun togglePlay() {
        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
        player.playWhenReady = !player.playWhenReady
        playFlash = PlayFlash(player.playWhenReady, ++flashToken)
    }

    /**
     * One press moves 10 seconds; holding the key speeds up. Presses add up and
     * the player is told once they stop, because every seek in a torrent costs
     * a re-prioritisation and a wait.
     */
    private fun seekBy(forward: Boolean, repeat: Int) {
        val duration = durationMs
        if (duration <= 0) return
        val stepSeconds = when {
            repeat < 6 -> 10
            repeat < 18 -> 30
            else -> 60
        }
        val base = pendingSeekMs ?: player.currentPosition
        val target = (base + (if (forward) 1 else -1) * stepSeconds * 1000L).coerceIn(0, duration)
        pendingSeekMs = target
        positionMs = target

        val current = seekFlash
        seekFlash = if (current != null && current.forward == forward) {
            current.copy(seconds = current.seconds + stepSeconds)
        } else {
            SeekFlash(forward, stepSeconds)
        }
        flashJob?.cancel()
        flashJob = scope.launch {
            delay(SEEK_FLASH_MS)
            seekFlash = null
        }

        seekJob?.cancel()
        seekJob = scope.launch {
            delay(SEEK_COMMIT_MS)
            player.seekTo(target)
            pendingSeekMs = null
        }
    }

    // ---- tracks ----

    private fun openPanel(kind: PanelKind) {
        hideJob?.cancel()
        panelOptions = when (kind) {
            PanelKind.Audio -> audioOptions()
            PanelKind.Subtitles -> subtitleOptions()
        }
        panelIndex = panelOptions.indexOfFirst { it.selected }.coerceAtLeast(0)
        panel = kind
    }

    private fun closePanel() {
        panel = null
        restartHideTimer()
    }

    private fun audioOptions(): List<TrackOption> {
        val options = mutableListOf<TrackOption>()
        for (group in player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }) {
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                val label = audioLabel(group.getTrackFormat(i), options.size + 1)
                options += TrackOption(label, group.isTrackSelected(i)) { selectTrack(C.TRACK_TYPE_AUDIO, group, i) }
            }
        }
        return options
    }

    private fun subtitleOptions(): List<TrackOption> {
        val groups = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
        val anySelected = groups.any { it.isSelected }
        val options = mutableListOf(TrackOption("Выключены", !anySelected) {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
        })
        for (group in groups) {
            for (i in 0 until group.length) {
                val format = group.getTrackFormat(i)
                val label = format.label ?: languageName(format.language) ?: "Субтитры ${options.size}"
                options += TrackOption(label, group.isTrackSelected(i)) { selectTrack(C.TRACK_TYPE_TEXT, group, i) }
            }
        }
        return options
    }

    private fun selectTrack(type: Int, group: Tracks.Group, index: Int) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(type, false)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
            .build()
    }

    private fun audioLabel(format: Format, number: Int): String {
        val channels = when (format.channelCount) {
            1 -> "моно"
            2 -> "стерео"
            6 -> "5.1"
            8 -> "7.1"
            else -> null
        }
        val codec = format.sampleMimeType?.let(::audioCodecName)
        val name = format.label ?: languageName(format.language) ?: "Дорожка $number"
        return listOfNotNull(name, channels, codec).joinToString(" · ")
    }

    /** Media3 reports MIME types ("audio/mp4a-latm"); viewers know codecs by their short names. */
    private fun audioCodecName(mimeType: String): String = when (val subtype = mimeType.substringAfter('/').lowercase()) {
        "mp4a-latm" -> "AAC"
        "ac3" -> "AC3"
        "eac3", "eac3-joc" -> "E-AC3"
        "vnd.dts" -> "DTS"
        "vnd.dts.hd" -> "DTS-HD"
        "true-hd" -> "TrueHD"
        "mpeg" -> "MP3"
        else -> subtype.removePrefix("x-").uppercase()
    }

    private fun languageName(code: String?): String? {
        if (code.isNullOrEmpty() || code == "und") return null
        val name = Locale.forLanguageTag(code).getDisplayLanguage(Locale("ru"))
        return name.takeIf { it.isNotEmpty() && it != code }?.replaceFirstChar { it.titlecase(Locale("ru")) }
    }

    // ---- player events ----

    override fun onTracksChanged(tracks: Tracks) {
        if (!preferredAudioApplied && preferredAudio != null && tracks.groups.isNotEmpty()) {
            preferredAudioApplied = true
            val audio = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
                .flatMap { group -> (0 until group.length).map { group to it } }
            audio.getOrNull(preferredAudio)?.let { (group, index) ->
                if (!group.isTrackSelected(index)) selectTrack(C.TRACK_TYPE_AUDIO, group, index)
            }
        }
        val audioTracks = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.sumOf { it.length }
        val hasText = tracks.groups.any { it.type == C.TRACK_TYPE_TEXT }
        buttons = buildList {
            add(ControlButton.Play)
            if (audioTracks > 1) add(ControlButton.Audio)
            if (hasText) add(ControlButton.Subtitles)
        }
        buttonIndex = buttonIndex.coerceIn(0, buttons.lastIndex)
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        playing = playWhenReady
    }

    override fun onPlaybackStateChanged(state: Int) {
        buffering = state == Player.STATE_BUFFERING
        if (!buffering) bufferingInfo = null
    }

    override fun onPlayerError(e: PlaybackException) {
        error = "Не удалось воспроизвести (${e.errorCodeName})"
    }

    private suspend fun swarmInfo(): String? = try {
        Api.torrents().firstOrNull { it.id == torrentId }?.let {
            "${formatSize(it.downloadRate)}/с · сидов ${it.seeders}"
        }
    } catch (e: Exception) {
        null
    }

    private companion object {
        const val CONTROLS_TIMEOUT_MS = 4500L
        const val SEEK_FLASH_MS = 900L
        const val SEEK_COMMIT_MS = 350L
    }
}

fun formatTime(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = total % 3600 / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
