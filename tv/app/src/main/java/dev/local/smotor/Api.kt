// Copyright (c) 2026 sinopsys. Original project: smotor, https://github.com/Sinopsys/smotor
// Licensed under the GNU AGPL v3; see LICENSE, NOTICE and TRADEMARK.md.

package dev.local.smotor

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.net.URLEncoder

data class Person(val name: String, val character: String, val photoUrl: String?)

/** Another catalogue entry: a recommendation or a part of a collection. */
data class Related(val titleId: String, val title: String, val year: Int, val posterUrl: String?)

data class FilmCollection(val name: String, val parts: List<Related>)

/** Poster, description and ratings, when the server found the title in its catalogue. */
data class Meta(
    val title: String,
    val originalTitle: String,
    val year: Int,
    val overview: String,
    val posterUrl: String?,
    val backdropUrl: String?,
    val runtimeMinutes: Int,
    val genres: List<String>,
    val rating: Double,
    val imdbRating: Double,
    val rottenTomatoes: Int,
    /** YouTube video id. */
    val trailer: String,
    val cast: List<Person>,
    val directors: List<String>,
    val similar: List<Related>,
    val collection: FilmCollection?,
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
data class Swarm(val downloadRate: Long, val seeders: Int, val peers: Int, val completed: Long, val size: Long)

/** Where the viewer stopped in a file. */
data class Progress(val positionMs: Long, val durationMs: Long, val watchedAt: Long, val finished: Boolean) {
    val fraction: Float get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val resumable: Boolean get() = !finished && positionMs > 0
}

/** Everything personal the server keeps for the viewer. */
data class ViewerState(val watch: Map<String, Progress>, val favorites: List<String>, val later: List<String>)

/** An Internet Archive film that can be added to the library. */
data class Found(val id: String, val title: String, val year: Int, val description: String, val imageUrl: String, val added: Boolean)

/** The app build published on the server. */
data class AppBuild(val versionCode: Int, val versionName: String)

/** Talks to smotor-server. */
object Api {
    /** Changes when the server is found at another address. */
    @Volatile
    var baseUrl: String = BuildConfig.SERVER_URL.trimEnd('/')

    fun streamUrl(torrentId: String, file: Int) = "$baseUrl/stream/$torrentId/$file"
    val appFileUrl: String get() = "$baseUrl/app.apk"

    suspend fun titles(): List<Title> = JSONArray(get("/api/titles")).list { title(getJSONObject(it)) }

    /** The line of text the server wants on every home screen; empty when there is none. */
    suspend fun announcement(): String = JSONObject(get("/api/announcement")).optString("text")

    suspend fun state(): ViewerState {
        val json = JSONObject(get("/api/state"))
        val watch = json.getJSONObject("watch")
        return ViewerState(
            watch = watch.keys().asSequence().associateWith { key ->
                val e = watch.getJSONObject(key)
                Progress(e.getLong("positionMs"), e.getLong("durationMs"), e.getLong("watchedAt"), e.getBoolean("finished"))
            },
            favorites = json.getJSONArray("favorites").list { getString(it) },
            later = json.getJSONArray("later").list { getString(it) },
        )
    }

    suspend fun saveWatch(key: String, positionMs: Long, durationMs: Long) {
        send("PUT", "/api/watch/$key", JSONObject().put("positionMs", positionMs).put("durationMs", durationMs))
    }

    suspend fun setFinished(keys: List<String>, finished: Boolean) {
        send("PUT", "/api/finished", JSONObject().put("keys", JSONArray(keys)).put("finished", finished))
    }

    suspend fun setListed(list: String, titleId: String, on: Boolean) {
        send("PUT", "/api/lists/$list/$titleId", JSONObject().put("on", on))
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
        return MediaInfo(
            durationSeconds = json.optDouble("duration", 0.0),
            video = video,
            audio = json.getJSONArray("audio").list {
                val a = getJSONObject(it)
                AudioTrack(a.getInt("index"), a.optString("language"), a.optString("title"), a.optString("codec"), a.optInt("channels"), a.optBoolean("default"))
            },
        )
    }

    suspend fun swarm(torrentId: String): Swarm? {
        val array = JSONArray(get("/api/torrents"))
        for (i in 0 until array.length()) {
            val t = array.getJSONObject(i)
            if (t.getString("id") == torrentId) {
                return Swarm(t.getLong("downloadRate"), t.getInt("seeders"), t.getInt("peers"), t.getLong("completed"), t.getLong("size"))
            }
        }
        return null
    }

    /** Internet Archive films matching the words; the most popular ones for an empty query. */
    suspend fun discover(query: String): List<Found> =
        JSONArray(get("/api/discover?q=" + URLEncoder.encode(query, "UTF-8"), readTimeoutMs = 40_000)).list {
            val f = getJSONObject(it)
            Found(f.getString("id"), f.optString("title"), f.optInt("year"), f.optString("description"), baseUrl + f.getString("image"), f.optBoolean("added"))
        }

    suspend fun addDiscovered(found: Found) {
        send("POST", "/api/discover/${found.id}", JSONObject().put("title", found.title).put("year", found.year), readTimeoutMs = 60_000)
    }

    /** The build on the server, or null when none was published. */
    suspend fun appBuild(): AppBuild? = try {
        val json = JSONObject(get("/api/app"))
        AppBuild(json.getInt("versionCode"), json.optString("versionName"))
    } catch (e: java.io.FileNotFoundException) {
        null
    }

    /**
     * Asks the local network where the server is. Returns its base URL, or
     * null when nothing answered.
     */
    suspend fun findServer(): String? = withContext(Dispatchers.IO) {
        try {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.soTimeout = 1500
                val question = "smotor?".toByteArray()
                socket.send(DatagramPacket(question, question.size, InetAddress.getByName("255.255.255.255"), DISCOVERY_PORT))
                val answer = DatagramPacket(ByteArray(64), 64)
                socket.receive(answer)
                val text = String(answer.data, 0, answer.length)
                val port = text.removePrefix("smotor:").toIntOrNull() ?: return@use null
                "http://${answer.address.hostAddress}:$port"
            }
        } catch (e: Exception) {
            null
        }
    }

    private const val DISCOVERY_PORT = 8090

    private fun title(t: JSONObject): Title {
        val meta = t.optJSONObject("meta")?.let { m ->
            Meta(
                title = m.getString("title"),
                originalTitle = m.optString("originalTitle"),
                year = m.optInt("year"),
                overview = m.optString("overview"),
                posterUrl = m.optString("poster").url(),
                backdropUrl = m.optString("backdrop").url(),
                runtimeMinutes = m.optInt("runtime"),
                genres = m.optJSONArray("genres").list { getString(it) },
                rating = m.optDouble("rating", 0.0),
                imdbRating = m.optDouble("imdbRating", 0.0),
                rottenTomatoes = m.optInt("rottenTomatoes"),
                trailer = m.optString("trailer"),
                cast = m.optJSONArray("cast").list {
                    val p = getJSONObject(it)
                    Person(p.getString("name"), p.optString("character"), p.optString("photo").url())
                },
                directors = m.optJSONArray("directors").list { getString(it) },
                similar = m.optJSONArray("similar").list { related(getJSONObject(it)) },
                collection = m.optJSONObject("collection")?.let { c ->
                    FilmCollection(c.optString("name"), c.optJSONArray("parts").list { related(getJSONObject(it)) })
                },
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

    /** The id matches [Title.id], so a related entry can be looked up in the library. */
    private fun related(r: JSONObject) = Related(
        titleId = "${r.getString("mediaType")}-${r.getInt("tmdbId")}",
        title = r.optString("title"),
        year = r.optInt("year"),
        posterUrl = r.optString("poster").url(),
    )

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

    private suspend fun get(path: String, readTimeoutMs: Int = 5000): String = request("GET", path, null, readTimeoutMs)

    private suspend fun send(method: String, path: String, body: JSONObject, readTimeoutMs: Int = 5000) {
        request(method, path, body.toString(), readTimeoutMs)
    }

    private suspend fun request(method: String, path: String, body: String?, readTimeoutMs: Int): String = withContext(Dispatchers.IO) {
        val connection = URL(baseUrl + path).openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 4000
        connection.readTimeout = readTimeoutMs
        // Lets the server's page show that this TV is connected.
        connection.setRequestProperty("X-Smotor-Client", "tv/" + BuildConfig.VERSION_NAME)
        try {
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toByteArray()) }
            }
            // Reading the stream is what throws on an error status.
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }
}
