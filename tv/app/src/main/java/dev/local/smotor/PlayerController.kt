// Copyright (c) 2026 sinopsys. Original project: smotor, https://github.com/Sinopsys/smotor
// Licensed under the GNU AGPL v3; see LICENSE, NOTICE and TRADEMARK.md.

package dev.local.smotor

import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.datasource.HttpDataSource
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

enum class ControlButton(val label: String) { Play(""), Audio("Звук"), Subtitles("Субтитры"), Stats("Статистика") }

enum class PanelKind(val title: String) { Audio("Звук"), Subtitles("Субтитры") }

data class TrackOption(val label: String, val selected: Boolean, val select: () -> Unit)

data class SeekFlash(val forward: Boolean, val seconds: Int)

data class PlayFlash(val playing: Boolean, val token: Int)

/** Something that stopped playback, said in the viewer's terms. [retry] offers OK to try again. */
data class Problem(val title: String, val detail: String, val retry: Boolean)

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
    /** Size of the file in bytes, for the average bitrate; 0 when unknown. */
    private val fileSize: Long,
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
    var problem by mutableStateOf<Problem?>(null); private set

    /** Set while playback waits on a torrent nobody is seeding. */
    var noSeeds by mutableStateOf(false); private set

    var statsVisible by mutableStateOf(false); private set
    /** Name and value of every figure in the statistics panel. */
    var stats by mutableStateOf(emptyList<Pair<String, String>>()); private set

    /** Target of seeks that were pressed but not yet sent to the player. */
    private var pendingSeekMs: Long? = null
    private var hideJob: Job? = null
    private var seekJob: Job? = null
    private var flashJob: Job? = null
    private var noticeJob: Job? = null
    private var backConsumed = false
    private var preferredAudioApplied = false
    private var flashToken = 0
    private var bufferingSince = 0L
    private var swarm: Swarm? = null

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
                // The swarm only matters while waiting on it, or while its numbers are on screen.
                if ((buffering || statsVisible) && torrentId != null) {
                    swarm = try {
                        Api.swarm(torrentId)
                    } catch (e: Exception) {
                        null
                    }
                }
                val current = swarm
                bufferingInfo = if (buffering && current != null) "${formatSize(current.downloadRate)}/с · сидов ${current.seeders}" else null
                noSeeds = buffering && current != null && current.seeders == 0 && current.downloadRate == 0L &&
                    System.currentTimeMillis() - bufferingSince > NO_SEEDS_AFTER_MS
                if (statsVisible) stats = collectStats()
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
            problem != null -> if (problem?.retry == true) retry()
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
                ControlButton.Stats -> {
                    statsVisible = !statsVisible
                    if (statsVisible) stats = collectStats()
                    restartHideTimer()
                }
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
        warnAboutUnsupported(tracks)
        val audioTracks = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.sumOf { it.length }
        val hasText = tracks.groups.any { it.type == C.TRACK_TYPE_TEXT }
        buttons = buildList {
            add(ControlButton.Play)
            if (audioTracks > 1) add(ControlButton.Audio)
            if (hasText) add(ControlButton.Subtitles)
            add(ControlButton.Stats)
        }
        buttonIndex = buttonIndex.coerceIn(0, buttons.lastIndex)
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        playing = playWhenReady
    }

    override fun onPlaybackStateChanged(state: Int) {
        val wasBuffering = buffering
        buffering = state == Player.STATE_BUFFERING
        if (buffering && !wasBuffering) bufferingSince = System.currentTimeMillis()
        if (!buffering) {
            bufferingInfo = null
            noSeeds = false
        }
    }

    private fun httpStatus(e: PlaybackException): Int? =
        generateSequence(e.cause) { it.cause }.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode

    override fun onPlayerError(e: PlaybackException) {
        problem = when (e.errorCode) {
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
            -> Problem(
                "Телевизор не умеет этот формат",
                listOfNotNull(formatSummary(), "Попробуй другую версию или озвучку.").joinToString("\n"),
                retry = false,
            )

            // The server is there and said no: its own words help more than a guess.
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> Problem(
                "Сервер отказался отдать видео",
                "${Api.baseUrl} ответил ошибкой${httpStatus(e)?.let { " $it" }.orEmpty()}. Подробности в журнале сервера.",
                retry = true,
            )

            // Connected, but no data came in time: the server is busy or the swarm is slow.
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> Problem(
                "Сервер долго не присылает видео",
                "${Api.baseUrl} на связи, но данные не идут: он занят или у раздачи нет источников.",
                retry = true,
            )

            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            -> Problem(
                "Сервер перестал отвечать",
                "Поток с ${Api.baseUrl} оборвался. Проверь сервер и сеть.\n${e.errorCodeName}${e.cause?.message?.let { ": $it" }.orEmpty()}",
                retry = true,
            )

            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> Problem(
                "Файла больше нет",
                "Раздачу удалили с сервера.",
                retry = false,
            )

            else -> Problem("Не удалось воспроизвести", "Код ошибки: ${e.errorCodeName}", retry = true)
        }
    }

    /** Tries again from where playback stopped. */
    private fun retry() {
        problem = null
        player.prepare()
        player.playWhenReady = true
    }

    /**
     * A file can play with a track the TV cannot decode: picture without
     * sound, or sound over a black screen. Say which, instead of leaving the
     * viewer to guess.
     */
    private fun warnAboutUnsupported(tracks: Tracks) {
        fun unsupported(type: Int): Format? {
            val groups = tracks.groups.filter { it.type == type }
            if (groups.isEmpty() || groups.any { it.isSupported }) return null
            return groups.first().getTrackFormat(0)
        }
        unsupported(C.TRACK_TYPE_VIDEO)?.let {
            problem = Problem(
                "Телевизор не умеет это видео",
                "Формат: ${videoCodecName(it)}. Попробуй другую версию.",
                retry = false,
            )
            return
        }
        unsupported(C.TRACK_TYPE_AUDIO)?.let {
            showNotice("Звук в формате ${it.sampleMimeType?.let(::audioCodecName) ?: "неизвестном"} не поддерживается: попробуй другую озвучку")
        }
    }

    private fun videoCodecName(format: Format): String = when (val subtype = format.sampleMimeType?.substringAfter('/')?.lowercase().orEmpty()) {
        "avc" -> "H.264"
        "hevc" -> "HEVC"
        "x-vnd.on2.vp9" -> "VP9"
        "x-vnd.on2.vp8" -> "VP8"
        "av01" -> "AV1"
        "mp4v-es" -> "MPEG-4"
        "dolby-vision" -> "Dolby Vision"
        "" -> "неизвестен"
        else -> subtype.uppercase()
    }

    /** "HEVC 3840×2160, звук DTS" for the file being played, as far as it is known. */
    private fun formatSummary(): String? {
        val video = player.videoFormat?.let { "${videoCodecName(it)} ${it.width}×${it.height}" }
        val audio = player.audioFormat?.sampleMimeType?.let { "звук " + audioCodecName(it) }
        return listOfNotNull(video, audio).joinToString(", ").takeIf { it.isNotEmpty() }
    }

    // ---- statistics ----

    private fun collectStats(): List<Pair<String, String>> = buildList {
        player.videoFormat?.let { video ->
            val frames = video.frameRate.takeIf { it > 0 }?.let { ", %.3f кадр/с".format(it).replace(".000", "") }.orEmpty()
            add("Видео" to "${videoCodecName(video)}, ${video.width}×${video.height}$frames")
        }
        player.audioFormat?.let { audio ->
            val codec = audio.sampleMimeType?.let(::audioCodecName) ?: "неизвестен"
            val rate = audio.sampleRate.takeIf { it > 0 }?.let { ", ${it / 1000} кГц" }.orEmpty()
            add("Звук" to "$codec, каналов: ${audio.channelCount}$rate")
        }
        val duration = durationMs
        if (fileSize > 0 && duration > 0) {
            add("Битрейт" to "%.1f Мбит/с в среднем".format(fileSize * 8.0 / (duration / 1000.0) / 1_000_000))
        }
        player.videoDecoderCounters?.let { counters ->
            counters.ensureUpdated()
            add("Пропущено кадров" to "${counters.droppedBufferCount} из ${counters.renderedOutputBufferCount + counters.droppedBufferCount}")
        }
        add("В буфере плеера" to "${((player.bufferedPosition - player.currentPosition) / 1000).coerceAtLeast(0)} с")
        swarm?.let { s ->
            add("Раздача" to "${formatSize(s.downloadRate)}/с, сидов ${s.seeders}, пиров ${s.peers}")
            if (s.size > 0) add("Скачано на сервер" to "${s.completed * 100 / s.size}% раздачи")
        }
    }

    private companion object {
        const val CONTROLS_TIMEOUT_MS = 4500L
        const val SEEK_FLASH_MS = 900L
        const val SEEK_COMMIT_MS = 350L
        const val NO_SEEDS_AFTER_MS = 12_000L
    }
}
