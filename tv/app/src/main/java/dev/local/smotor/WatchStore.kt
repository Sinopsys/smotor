package dev.local.smotor

import android.content.Context

/** Where the viewer stopped in a file. */
data class Progress(val positionMs: Long, val durationMs: Long, val watchedAt: Long, val finished: Boolean) {
    val fraction: Float get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val resumable: Boolean get() = !finished && positionMs > 0
}

/**
 * Watch history and remembered choices, kept on the TV. Files are identified
 * by [Source.key].
 */
class WatchStore(context: Context) {
    private val prefs = context.getSharedPreferences("watch", Context.MODE_PRIVATE)

    /**
     * Records where playback stopped. The first half minute does not count as
     * started, and the last five percent counts as finished.
     */
    fun save(key: String, positionMs: Long, durationMs: Long) {
        if (durationMs <= 0) return
        val finished = positionMs >= durationMs * 95 / 100
        val started = positionMs > 30_000
        prefs.edit().apply {
            if (!started && !finished) {
                remove("$key/p")
            } else {
                putLong("$key/p", if (finished) 0 else positionMs)
                putLong("$key/d", durationMs)
                putLong("$key/t", System.currentTimeMillis())
                putBoolean("$key/f", finished)
            }
        }.apply()
    }

    fun progress(key: String): Progress? {
        if (!prefs.contains("$key/p")) return null
        return Progress(
            positionMs = prefs.getLong("$key/p", 0),
            durationMs = prefs.getLong("$key/d", 0),
            watchedAt = prefs.getLong("$key/t", 0),
            finished = prefs.getBoolean("$key/f", false),
        )
    }

    /** A per-title preference such as the quality or audio track last picked. */
    fun choice(titleId: String, name: String): String? = prefs.getString("choice/$titleId/$name", null)

    fun rememberChoice(titleId: String, name: String, value: String) {
        prefs.edit().putString("choice/$titleId/$name", value).apply()
    }
}
