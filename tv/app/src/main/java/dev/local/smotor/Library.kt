// Copyright (c) 2026 sinopsys. Original project: smotor, https://github.com/Sinopsys/smotor
// Licensed under the GNU AGPL v3; see LICENSE, NOTICE and TRADEMARK.md.

package dev.local.smotor

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The app's picture of the server: the catalogue, the announcement and what
 * the viewer did. One instance for the whole process, kept fresh by polling,
 * so the browsing screens and the player always agree.
 */
object Library {
    var titles by mutableStateOf<List<Title>?>(null); private set
    var announcement by mutableStateOf(""); private set
    var watch by mutableStateOf(emptyMap<String, Progress>()); private set
    var favorites by mutableStateOf(emptyList<String>()); private set
    var later by mutableStateOf(emptyList<String>()); private set

    /** True while the server cannot be reached. */
    var offline by mutableStateOf(false); private set

    /** A newer build waiting on the server, if any. */
    var update by mutableStateOf<AppBuild?>(null); private set

    /** Viewer's choice to keep finished titles off the browsing shelves. */
    var hideWatched by mutableStateOf(false); private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var prefs: SharedPreferences
    private var started = false

    fun start(context: Context) {
        if (started) return
        started = true
        prefs = context.applicationContext.getSharedPreferences("smotor", Context.MODE_PRIVATE)
        prefs.getString(KEY_SERVER, null)?.let { Api.baseUrl = it }
        hideWatched = prefs.getBoolean(KEY_HIDE_WATCHED, false)
        scope.launch { keepFresh() }
        scope.launch { watchForUpdates() }
    }

    private suspend fun keepFresh() {
        var failures = 0
        while (true) {
            try {
                refresh()
                failures = 0
                offline = false
            } catch (e: Exception) {
                failures++
                // One slow answer is not an outage; two in a row is.
                if (failures >= 2) {
                    offline = true
                    lookForServer()
                }
            }
            delay(REFRESH_MS)
        }
    }

    private suspend fun refresh() {
        titles = Api.titles()
        announcement = Api.announcement()
        applyState(Api.state())
    }

    private fun applyState(state: ViewerState) {
        watch = state.watch
        favorites = state.favorites
        later = state.later
    }

    /** The server may have moved to another address; ask the network. */
    private suspend fun lookForServer() {
        val found = Api.findServer() ?: return
        if (found != Api.baseUrl) {
            Api.baseUrl = found
            prefs.edit().putString(KEY_SERVER, found).apply()
        }
    }

    private suspend fun watchForUpdates() {
        while (true) {
            try {
                update = Api.appBuild()?.takeIf { it.versionCode > BuildConfig.VERSION_CODE }
            } catch (e: Exception) {
                // No answer now; the next round asks again.
            }
            delay(UPDATE_CHECK_MS)
        }
    }

    // ---- watch history ----

    fun progress(key: String): Progress? = watch[key]

    /** The viewer's most recent progress in any version of an episode. */
    fun progress(episode: Episode): Progress? = episode.sources.mapNotNull { watch[it.key] }.maxByOrNull { it.watchedAt }

    /** Whether everything in the title was watched to the end. */
    fun isWatched(title: Title): Boolean = when {
        title.isSeries -> title.seasons.isNotEmpty() && title.seasons.all { s -> s.episodes.all { progress(it)?.finished == true } }
        else -> title.sources.any { watch[it.key]?.finished == true }
    }

    /** Called by the player while and after a file plays. */
    fun reportProgress(key: String, positionMs: Long, durationMs: Long) {
        if (durationMs <= 0) return
        // Mirror the server's rules so the screens update before it answers.
        val finished = positionMs >= durationMs * 95 / 100
        if (finished || positionMs > 30_000) {
            watch = watch + (key to Progress(if (finished) 0 else positionMs, durationMs, System.currentTimeMillis(), finished))
        }
        scope.launch {
            try {
                Api.saveWatch(key, positionMs, durationMs)
            } catch (e: Exception) {
                // The position is lost if the server is away; the next report repeats it.
            }
        }
    }

    /** Marks the whole title watched or not, without playing it. */
    fun setWatched(title: Title, watched: Boolean) {
        val keys = if (title.isSeries) {
            title.seasons.flatMap { s -> s.episodes.flatMap { e -> if (watched) e.sources.take(1).map { it.key } else e.sources.map { it.key } } }
        } else {
            if (watched) title.sources.take(1).map { it.key } else title.sources.map { it.key }
        }
        if (keys.isEmpty()) return
        val now = System.currentTimeMillis()
        watch = if (watched) watch + keys.associateWith { Progress(0, 0, now, true) } else watch - keys.toSet()
        change { Api.setFinished(keys, watched) }
    }

    // ---- lists ----

    fun toggleFavorite(title: Title) {
        val on = title.id !in favorites
        favorites = if (on) listOf(title.id) + favorites else favorites - title.id
        change { Api.setListed("favorite", title.id, on) }
    }

    fun toggleLater(title: Title) {
        val on = title.id !in later
        later = if (on) listOf(title.id) + later else later - title.id
        change { Api.setListed("later", title.id, on) }
    }

    fun toggleHideWatched() {
        hideWatched = !hideWatched
        prefs.edit().putBoolean(KEY_HIDE_WATCHED, hideWatched).apply()
    }

    /** Sends a change, then re-reads the truth, so a failed change does not linger on screen. */
    private fun change(request: suspend () -> Unit) {
        scope.launch {
            try {
                request()
            } catch (e: Exception) {
                // Falls through to the re-read, which undoes the optimistic update.
            }
            try {
                applyState(Api.state())
            } catch (e: Exception) {
                // The regular refresh will catch up.
            }
        }
    }

    /** Adds an Internet Archive film; the title then arrives with a regular refresh. */
    suspend fun add(found: Found) {
        Api.addDiscovered(found)
        try {
            refresh()
        } catch (e: Exception) {
            // Added on the server; it shows up at the next refresh.
        }
    }

    // ---- remembered choices ----

    /** A per-title preference such as the quality or audio track last picked. */
    fun choice(titleId: String, name: String): String? = prefs.getString("choice/$titleId/$name", null)

    fun rememberChoice(titleId: String, name: String, value: String) {
        prefs.edit().putString("choice/$titleId/$name", value).apply()
    }

    private const val REFRESH_MS = 3000L
    private const val UPDATE_CHECK_MS = 10 * 60 * 1000L
    private const val KEY_SERVER = "server"
    private const val KEY_HIDE_WATCHED = "hideWatched"
}
