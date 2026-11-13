package dev.local.smotor

import java.util.Locale

private val Russian = Locale("ru")

fun formatSize(bytes: Long): String {
    val units = listOf("Б", "КБ", "МБ", "ГБ", "ТБ")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1024 && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    return if (unit < 2) "%.0f %s".format(value, units[unit]) else "%.1f %s".format(value, units[unit])
}

/** Playback time: "1:02:03" or "2:03". */
fun formatTime(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = total % 3600 / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** Length of a film: "1 ч 28 мин". */
fun formatRuntime(minutes: Int): String = when {
    minutes < 60 -> "$minutes мин"
    minutes % 60 == 0 -> "${minutes / 60} ч"
    else -> "${minutes / 60} ч ${minutes % 60} мин"
}

/** "ru", "rus" or "eng" as "Русский", "Английский"; an unknown code is shown as is. */
fun languageName(code: String): String? {
    if (code.isEmpty() || code == "und") return null
    val name = Locale.forLanguageTag(code).getDisplayLanguage(Russian)
    return name.takeIf { it.isNotEmpty() && !it.equals(code, ignoreCase = true) }
        ?.replaceFirstChar { it.titlecase(Russian) }
        ?: code.uppercase()
}

fun codecName(codec: String): String = when (codec.lowercase()) {
    "hevc", "h265" -> "HEVC"
    "h264", "avc" -> "H.264"
    "mpeg4" -> "MPEG-4"
    "ac3" -> "AC3"
    "eac3" -> "E-AC3"
    "dts" -> "DTS"
    "truehd" -> "TrueHD"
    else -> codec.uppercase()
}

fun resolutionName(v: VideoInfo): String = when {
    v.width >= 3800 || v.height >= 2000 -> "4K"
    v.width >= 1900 || v.height >= 1000 -> "1080p"
    v.width >= 1260 || v.height >= 700 -> "720p"
    else -> "SD"
}

/** "Русский · 5.1 · AC3": the track's own title when it has one, else its language. */
fun audioName(track: AudioTrack): String {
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

/** "2010 · 1 ч 28 мин · фэнтези, приключения" */
fun facts(title: Title): String = buildList {
    val meta = title.meta
    meta?.year?.takeIf { it > 0 }?.let { add(it.toString()) }
    if (title.isSeries) {
        val episodes = title.seasons.sumOf { it.episodes.size }
        if (title.seasons.size > 1) add("сезонов: ${title.seasons.size}")
        if (episodes > 0) add("серий: $episodes")
    } else {
        meta?.runtimeMinutes?.takeIf { it > 0 }?.let { add(formatRuntime(it)) }
    }
    meta?.genres?.take(2)?.takeIf { it.isNotEmpty() }?.let { add(it.joinToString(", ")) }
    if (!title.ready) add("получаю описание раздачи…")
}.joinToString("  ·  ")

fun episodeLabel(season: Season, episode: Episode): String = "Сезон ${season.number} · Серия ${episode.number}"
