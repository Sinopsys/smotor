package dev.local.smotor

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class TorrentFile(val index: Int, val path: String, val size: Long, val video: Boolean)

/** Poster, description and friends, when the server found the title in its catalogue. */
data class Meta(
    val title: String,
    val year: Int,
    val overview: String,
    val posterUrl: String?,
    val backdropUrl: String?,
    val runtimeMinutes: Int,
    val genres: List<String>,
    val rating: Double,
    val imdbRating: Double,
    val rottenTomatoes: Int,
)

data class VideoInfo(val codec: String, val width: Int, val height: Int, val hdr: Boolean)

/** [index] counts audio tracks only, in file order. */
data class AudioTrack(
    val index: Int,
    val language: String,
    val title: String,
    val codec: String,
    val channels: Int,
    val default: Boolean,
)

/** What is inside one video file, as read by the server. */
data class MediaInfo(val durationSeconds: Double, val video: VideoInfo?, val audio: List<AudioTrack>)

data class Torrent(
    val id: String,
    val name: String,
    val meta: Meta?,
    val ready: Boolean,
    val size: Long,
    val completed: Long,
    val peers: Int,
    val seeders: Int,
    val downloadRate: Long,
    val files: List<TorrentFile>,
) {
    /** Video files in viewing order: torrents list them in no particular order. */
    val videos: List<TorrentFile> by lazy { files.filter { it.video }.sortedWith(compareBy(naturalOrder) { it.path }) }
    val title: String get() = meta?.title ?: name.ifEmpty { id }
}

/** Talks to smotor-server. */
object Api {
    val baseUrl: String = BuildConfig.SERVER_URL.trimEnd('/')

    fun streamUrl(torrent: Torrent, file: TorrentFile) = "$baseUrl/stream/${torrent.id}/${file.index}"

    suspend fun torrents(): List<Torrent> = parse(JSONArray(get("/api/torrents", readTimeoutMs = 4000)))

    /**
     * Tracks inside a file. The first request for a file makes the server read
     * its headers out of the swarm, which can take a while.
     */
    suspend fun media(torrentId: String, fileIndex: Int): MediaInfo {
        val json = JSONObject(get("/api/torrents/$torrentId/files/$fileIndex/media", readTimeoutMs = 100_000))
        val video = json.optJSONObject("video")?.let {
            VideoInfo(it.getString("codec"), it.optInt("width"), it.optInt("height"), it.optBoolean("hdr"))
        }
        val audio = json.getJSONArray("audio")
        return MediaInfo(
            durationSeconds = json.optDouble("duration", 0.0),
            video = video,
            audio = List(audio.length()) { i ->
                val a = audio.getJSONObject(i)
                AudioTrack(
                    index = a.getInt("index"),
                    language = a.optString("language"),
                    title = a.optString("title"),
                    codec = a.optString("codec"),
                    channels = a.optInt("channels"),
                    default = a.optBoolean("default"),
                )
            },
        )
    }

    private suspend fun get(path: String, readTimeoutMs: Int): String = withContext(Dispatchers.IO) {
        val connection = URL(baseUrl + path).openConnection() as HttpURLConnection
        connection.connectTimeout = 4000
        connection.readTimeout = readTimeoutMs
        try {
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun parse(array: JSONArray): List<Torrent> = List(array.length()) { i ->
        val t = array.getJSONObject(i)
        val files = t.getJSONArray("files")
        val meta = t.optJSONObject("meta")?.let { m ->
            Meta(
                title = m.getString("title"),
                year = m.optInt("year"),
                overview = m.optString("overview"),
                posterUrl = m.optString("poster").takeIf { it.isNotEmpty() }?.let { baseUrl + it },
                backdropUrl = m.optString("backdrop").takeIf { it.isNotEmpty() }?.let { baseUrl + it },
                runtimeMinutes = m.optInt("runtime"),
                genres = m.optJSONArray("genres")?.let { g -> List(g.length()) { g.getString(it) } }.orEmpty(),
                rating = m.optDouble("rating", 0.0),
                imdbRating = m.optDouble("imdbRating", 0.0),
                rottenTomatoes = m.optInt("rottenTomatoes"),
            )
        }
        Torrent(
            id = t.getString("id"),
            name = t.getString("name"),
            meta = meta,
            ready = t.getBoolean("ready"),
            size = t.getLong("size"),
            completed = t.getLong("completed"),
            peers = t.getInt("peers"),
            seeders = t.getInt("seeders"),
            downloadRate = t.getLong("downloadRate"),
            files = List(files.length()) { j ->
                val f = files.getJSONObject(j)
                TorrentFile(f.getInt("index"), f.getString("path"), f.getLong("size"), f.getBoolean("video"))
            },
        )
    }
}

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

/** Compares names the way people read them: "Episode 2" before "Episode 10". */
private val naturalOrder = Comparator<String> { a, b ->
    val chunk = Regex("\\d+|\\D+")
    val left = chunk.findAll(a.lowercase()).map { it.value }.toList()
    val right = chunk.findAll(b.lowercase()).map { it.value }.toList()
    for (i in 0 until minOf(left.size, right.size)) {
        val x = left[i]
        val y = right[i]
        val result = if (x[0].isDigit() && y[0].isDigit()) {
            compareValuesBy(x, y, { it.trimStart('0').length }, { it.trimStart('0') })
        } else {
            x.compareTo(y)
        }
        if (result != 0) return@Comparator result
    }
    left.size - right.size
}
