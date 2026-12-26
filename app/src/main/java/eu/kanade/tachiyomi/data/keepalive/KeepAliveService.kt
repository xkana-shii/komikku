package eu.kanade.tachiyomi.data.keepalive

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.ui.base.place.PlaceStore
import eu.kanade.tachiyomi.util.system.notificationBuilder
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.kmk.KMR

// KNS -->
/**
 * Keeps the process alive while the app is in the background, so Android does not throw away the
 * open screens (browse results, searches, loaded reader pages). Swiping the app away stops it.
 */
class KeepAliveService : Service() {

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = notificationBuilder(Notifications.CHANNEL_KEEP_ALIVE) {
            setSmallIcon(R.drawable.ic_komikku)
            setContentTitle(stringResource(KMR.strings.keep_in_background_notification))
            setContentIntent(resumeAppIntent())
            setOngoing(true)
            setShowWhen(false)
            setPriority(NotificationCompat.PRIORITY_MIN)
        }.build()
        try {
            ServiceCompat.startForeground(
                this,
                Notifications.ID_KEEP_ALIVE,
                notification,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                } else {
                    0
                },
            )
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to keep the app in the background" }
            stopSelf()
        }
        // Nothing is left to keep once the process has died, so don't come back on its own
        return START_NOT_STICKY
    }

    /** The launcher's intent brings the open task back as it was left. */
    private fun resumeAppIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        packageManager.getLaunchIntentForPackage(packageName),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Closed by the user, so the next start is a fresh one
        PlaceStore.clearAll(this)
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        /** Only allowed while the app is in the foreground. */
        fun start(context: Context) {
            try {
                context.startService(Intent(context, KeepAliveService::class.java))
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to keep the app in the background" }
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, KeepAliveService::class.java))
        }
    }
}
// KNS <--
