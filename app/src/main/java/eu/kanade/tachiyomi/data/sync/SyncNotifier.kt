package eu.kanade.tachiyomi.data.sync

import android.content.Context
import android.graphics.BitmapFactory
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dev.icerock.moko.resources.StringResource
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.data.SyncStatus
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.notify
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.kmk.KMR
import mihon.icons.materialsymbols.R as MaterialSymbolsR
import tachiyomi.i18n.R as I18nR
import tachiyomi.i18n.sy.R as SyR

class SyncNotifier(
    private val context: Context,
    private val preferences: SecurityPreferences,
    // KMK -->
    private val syncStatus: SyncStatus,
    // KMK <--
) {

    private val progressNotificationBuilder = context.notificationBuilder(
        Notifications.CHANNEL_SYNC_LIBRARY,
    ) {
        setSmallIcon(R.drawable.ic_komikku)
        setColor(ContextCompat.getColor(context, R.color.ic_launcher))
        setLargeIcon(BitmapFactory.decodeResource(context.resources, R.drawable.komikku))
        setAutoCancel(false)
        setOngoing(true)
        setOnlyAlertOnce(true)
    }

    private val completeNotificationBuilder = context.notificationBuilder(
        Notifications.CHANNEL_SYNC_LIBRARY,
    ) {
        setSmallIcon(R.drawable.ic_komikku)
        setColor(ContextCompat.getColor(context, R.color.ic_launcher))
        setLargeIcon(BitmapFactory.decodeResource(context.resources, R.drawable.komikku))
        setAutoCancel(false)
    }

    private fun NotificationCompat.Builder.show(id: Int) {
        context.notify(id, build())
    }

    suspend fun showSyncProgress(
        content: String = "",
        progress: Int = 0,
        maxAmount: Int = 100,
    ): NotificationCompat.Builder {
        val builder = with(progressNotificationBuilder) {
            setContentTitle(context.getString(I18nR.string.syncing_library))

            if (!preferences.hideNotificationContent.get()) {
                setContentText(content)
            }

            setProgress(maxAmount, progress, true)
            setOnlyAlertOnce(true)
            // KMK -->
            syncStatus.updateProgress(progress.toFloat() / maxAmount)
            // KMK <--

            clearActions()
            addAction(
                MaterialSymbolsR.drawable.rounded_close,
                context.getString(I18nR.string.action_cancel),
                NotificationReceiver.cancelSyncPendingBroadcast(context, Notifications.ID_SYNC_PROGRESS),
            )
        }

        // KMK -->
        // Avoid calling show() before returning builder for ForegroundInfo.
        // Calling show() here can cause duplicate notifications, as setForegroundSafely will display the notification using the returned builder.
        // builder.show(Notifications.ID_SYNC_PROGRESS)
        // KMK <--

        return builder
    }

    // KNS -->
    private var shownStage: SyncStage? = null
    private var shownAt = 0L

    /**
     * Shows how far [stage] has got in the notification and the banner. A [total] of 0 means there's nothing to count.
     * Safe to call for every item, as only a new stage, the last item and two updates a second are shown.
     */
    @Synchronized
    fun showStage(stage: SyncStage, done: Int = 0, total: Int = 0) {
        val now = System.currentTimeMillis()
        if (stage == shownStage && done < total && now - shownAt < STAGE_UPDATE_MILLIS) return
        shownStage = stage
        shownAt = now

        syncStatus.progress.value = if (total > 0) done.toFloat() / total else 0f
        val title = context.stringResource(stage.title)
        with(progressNotificationBuilder) {
            setContentTitle(context.getString(I18nR.string.syncing_library))
            setContentText(
                when {
                    total <= 0 -> title
                    stage.isPercent -> "$title ($done%)"
                    else -> "$title ($done/$total)"
                },
            )
            setProgress(total, done, total <= 0)
            clearActions()
            addAction(
                MaterialSymbolsR.drawable.rounded_close,
                context.getString(I18nR.string.action_cancel),
                NotificationReceiver.cancelSyncPendingBroadcast(context, Notifications.ID_SYNC_PROGRESS),
            )
            show(Notifications.ID_SYNC_PROGRESS)
        }
    }
    // KNS <--

    fun showSyncError(error: String?) {
        context.cancelNotification(Notifications.ID_SYNC_PROGRESS)

        with(completeNotificationBuilder) {
            setContentTitle(context.getString(SyR.string.sync_error))
            setContentText(error)

            show(Notifications.ID_SYNC_COMPLETE)
        }
    }

    fun showSyncSuccess(message: String?) {
        context.cancelNotification(Notifications.ID_SYNC_PROGRESS)

        with(completeNotificationBuilder) {
            setContentTitle(context.getString(SyR.string.sync_complete))
            setContentText(message)

            show(Notifications.ID_SYNC_COMPLETE)
        }
    }
}

// KNS -->
private const val STAGE_UPDATE_MILLIS = 500L

/** The parts of a sync, in the order they happen. */
enum class SyncStage(val title: StringResource, val isPercent: Boolean = false) {
    PREPARING(KMR.strings.sync_stage_preparing),
    SENDING(KMR.strings.sync_stage_sending, isPercent = true),
    WAITING(KMR.strings.sync_stage_waiting),
    DOWNLOADING(KMR.strings.sync_stage_downloading, isPercent = true),
    COMPARING(KMR.strings.sync_stage_comparing),
    CHECKING_REMOVED(KMR.strings.sync_stage_checking_removed),
}
// KNS <--
