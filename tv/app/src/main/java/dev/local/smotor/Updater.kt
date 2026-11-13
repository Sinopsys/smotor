package dev.local.smotor

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * Installs the build the server offers. The system asks the viewer to confirm
 * the first update; once the app has installed itself, later ones need no
 * confirmation.
 */
object Updater {
    /** What to tell the viewer about an update in progress; null when idle. */
    var status by mutableStateOf<String?>(null); private set

    suspend fun install(context: Context) {
        if (status != null) return
        status = "Скачиваю обновление…"
        try {
            withContext(Dispatchers.IO) { downloadAndCommit(context.applicationContext) }
            status = "Устанавливаю…"
        } catch (e: Exception) {
            status = null
            lastError = "Не удалось скачать обновление"
        }
    }

    /** Set when the last attempt failed; shown once and cleared by the screen. */
    var lastError by mutableStateOf<String?>(null)

    private fun downloadAndCommit(context: Context) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            val connection = URL(Api.appFileUrl).openConnection() as HttpURLConnection
            connection.connectTimeout = 5000
            connection.readTimeout = 30_000
            try {
                connection.inputStream.use { input ->
                    session.openWrite("smotor.apk", 0, connection.contentLengthLong).use { output ->
                        input.copyTo(output)
                        session.fsync(output)
                    }
                }
            } finally {
                connection.disconnect()
            }
            val result = PendingIntent.getBroadcast(
                context, sessionId, Intent(context, InstallReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            session.commit(result.intentSender)
        }
    }

    internal fun finished(error: String?) {
        status = null
        lastError = error
    }
}

/** Hears how the installation went, and shows the system's confirmation when it wants one. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return Updater.finished("Система не показала подтверждение")
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            // On success the system restarts the app, so there is nobody left to tell.
            PackageInstaller.STATUS_SUCCESS -> Updater.finished(null)
            PackageInstaller.STATUS_FAILURE_ABORTED -> Updater.finished(null)
            else -> Updater.finished("Обновление не установилось: " + (intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "причина неизвестна"))
        }
    }
}
