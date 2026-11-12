package dev.local.smotor

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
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
    val rating: Double,
)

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
    val videos: List<TorrentFile> get() = files.filter { it.video }
    val title: String get() = meta?.title ?: name.ifEmpty { id }
}

/** Talks to smotor-server. */
object Api {
    val baseUrl: String = BuildConfig.SERVER_URL.trimEnd('/')

    fun streamUrl(torrent: Torrent, file: TorrentFile) = "$baseUrl/stream/${torrent.id}/${file.index}"

    suspend fun torrents(): List<Torrent> = withContext(Dispatchers.IO) {
        val connection = URL("$baseUrl/api/torrents").openConnection() as HttpURLConnection
        connection.connectTimeout = 4000
        connection.readTimeout = 4000
        try {
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            parse(JSONArray(body))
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
                rating = m.optDouble("rating", 0.0),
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
