package dev.local.smotor

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Poster, description and ratings, when the server found the title in its catalogue. */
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

/** A subtitle file that sits next to the video in the torrent. */
data class Sidecar(val file: Int, val ext: String, val tag: String)

/** One playable file: one version of a film or of an episode. */
data class Source(
    val torrentId: String,
    val file: Int,
    /** "1080p", "720p · REDUX"; empty when the server could not tell. */
    val quality: String,
    val size: Long,
    val subtitles: List<Sidecar>,
) {
    /** Identifies the file in the watch history. */
    val key: String get() = "$torrentId/$file"
}

data class Episode(
    val number: Int,
    val name: String,
    val overview: String,
    val stillUrl: String?,
    val runtimeMinutes: Int,
    val sources: List<Source>,
)

data class Season(val number: Int, val episodes: List<Episode>)

/** What the viewer browses: one film or one series, however many torrents carry it. */
data class Title(
    val id: String,
    val isSeries: Boolean,
    val name: String,
    val ready: Boolean,
    /** Unix seconds of the newest torrent carrying it. */
    val addedAt: Long,
    val meta: Meta?,
    /** Films: the playable versions. */
    val sources: List<Source>,
    /** Series. */
    val seasons: List<Season>,
) {
    val title: String get() = meta?.title ?: name
    val playable: Boolean get() = sources.isNotEmpty() || seasons.any { it.episodes.isNotEmpty() }
}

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

/** How the download of a torrent is going right now. */
data class Swarm(val downloadRate: Long, val seeders: Int)

/** Talks to smotor-server. */
object Api {
    val baseUrl: String = BuildConfig.SERVER_URL.trimEnd('/')

    fun streamUrl(torrentId: String, file: Int) = "$baseUrl/stream/$torrentId/$file"

    suspend fun titles(): List<Title> {
        val array = JSONArray(get("/api/titles", readTimeoutMs = 5000))
        return List(array.length()) { title(array.getJSONObject(it)) }
    }

    /**
     * Tracks inside a file. The first request for a file makes the server read
     * its headers out of the swarm, which can take a while.
     */
    suspend fun media(source: Source): MediaInfo {
        val json = JSONObject(get("/api/torrents/${source.torrentId}/files/${source.file}/media", readTimeoutMs = 100_000))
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

    /** The line of text the server wants on every home screen; empty when there is none. */
    suspend fun announcement(): String =
        JSONObject(get("/api/announcement", readTimeoutMs = 4000)).optString("text")

    suspend fun swarm(torrentId: String): Swarm? {
        val array = JSONArray(get("/api/torrents", readTimeoutMs = 4000))
        for (i in 0 until array.length()) {
            val t = array.getJSONObject(i)
            if (t.getString("id") == torrentId) return Swarm(t.getLong("downloadRate"), t.getInt("seeders"))
        }
        return null
    }

    private fun title(t: JSONObject): Title {
        val meta = t.optJSONObject("meta")?.let { m ->
            Meta(
                title = m.getString("title"),
                year = m.optInt("year"),
                overview = m.optString("overview"),
                posterUrl = m.optString("poster").url(),
                backdropUrl = m.optString("backdrop").url(),
                runtimeMinutes = m.optInt("runtime"),
                genres = m.optJSONArray("genres").list { getString(it) },
                rating = m.optDouble("rating", 0.0),
                imdbRating = m.optDouble("imdbRating", 0.0),
                rottenTomatoes = m.optInt("rottenTomatoes"),
            )
        }
        return Title(
            id = t.getString("id"),
            isSeries = t.getString("kind") == "series",
            name = t.getString("name"),
            ready = t.getBoolean("ready"),
            addedAt = t.optLong("addedAt"),
            meta = meta,
            sources = t.optJSONArray("sources").list { source(getJSONObject(it)) },
            seasons = t.optJSONArray("seasons").list {
                val s = getJSONObject(it)
                Season(
                    number = s.getInt("number"),
                    episodes = s.getJSONArray("episodes").list { e ->
                        val episode = getJSONObject(e)
                        Episode(
                            number = episode.getInt("number"),
                            name = episode.optString("name"),
                            overview = episode.optString("overview"),
                            stillUrl = episode.optString("still").url(),
                            runtimeMinutes = episode.optInt("runtime"),
                            sources = episode.getJSONArray("sources").list { source(getJSONObject(it)) },
                        )
                    },
                )
            },
        )
    }

    private fun source(s: JSONObject) = Source(
        torrentId = s.getString("torrentId"),
        file = s.getInt("file"),
        quality = s.optString("quality"),
        size = s.optLong("size"),
        subtitles = s.optJSONArray("subtitles").list {
            val sub = getJSONObject(it)
            Sidecar(sub.getInt("file"), sub.getString("ext"), sub.optString("tag"))
        },
    )

    /** Server paths become full URLs; an absent field becomes null. */
    private fun String.url(): String? = takeIf { it.isNotEmpty() }?.let { baseUrl + it }

    private fun <T> JSONArray?.list(item: JSONArray.(Int) -> T): List<T> =
        if (this == null) emptyList() else List(length()) { item(it) }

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
}
