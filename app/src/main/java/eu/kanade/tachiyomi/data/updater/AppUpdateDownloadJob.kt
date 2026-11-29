package eu.kanade.tachiyomi.data.updater

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.ProgressListener
import eu.kanade.tachiyomi.util.lang.Hash
import eu.kanade.tachiyomi.util.storage.getUriCompat
import eu.kanade.tachiyomi.util.system.connectivityManager
import eu.kanade.tachiyomi.util.system.isConnectedToWifi
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.notificationManager
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.updaterEnabled
import eu.kanade.tachiyomi.util.system.workManager
import exh.log.xLogE
import exh.source.ExhPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mihon.app.di.AppGraph
import mihon.app.di.appGraph
import mihon.core.metro.AppCoroutineScope
import mihon.core.metro.metroGraph
import okhttp3.internal.http2.ErrorCode
import okhttp3.internal.http2.StreamResetException
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.release.service.AppUpdatePolicy
import tachiyomi.i18n.MR
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

class AppUpdateDownloadJob(private val context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    private val graph: AppGraph = context.metroGraph()

    @Inject private lateinit var network: NetworkHelper

    // KMK -->
    private val notifier = AppUpdateNotifier(context)
    // KMK <--

    // KMK -->
    @Inject private lateinit var exhPreferences: ExhPreferences
    // KMK <--

    // KUN -->
    // Use the application scope for the post-install check instead of the deprecated GlobalScope
    // helpers (launchUI was marked @DelicateCoroutinesApi).
    @Inject @AppCoroutineScope
    private lateinit var appScope: CoroutineScope
    // KUN <--

    override suspend fun doWork(): Result {
        // KUN -->
        if (!updaterEnabled) return Result.success()
        // KUN <--
        graph.inject(this)
        // KMK -->
        val idleRun = inputData.getBoolean(SCHEDULED_RUN, false)
        if (idleRun) {
            if (!context.packageManager.canRequestPackageInstalls()) {
                return Result.failure()
            }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
                val restrictions = exhPreferences.appShouldAutoUpdate.get()
                if ((
                        AppUpdatePolicy.DEVICE_ONLY_ON_WIFI in restrictions &&
                            !context.isConnectedToWifi()
                        ) ||
                    (
                        AppUpdatePolicy.DEVICE_NETWORK_NOT_METERED in restrictions &&
                            context.connectivityManager.isActiveNetworkMetered
                        )
                ) {
                    return Result.retry()
                }
            }
        }
        // KMK <--

        val url = inputData.getString(EXTRA_DOWNLOAD_URL)
        // KNS --> Keep the release tag separate from the notification's fallback title.
        val releaseVersion = inputData.getString(EXTRA_DOWNLOAD_TITLE)
        val title = releaseVersion ?: context.stringResource(MR.strings.app_name)
        // KNS <--
        // KUN -->
        val digest = inputData.getString(EXTRA_DOWNLOAD_DIGEST)
        // KUN <--
        // KNS --> Preview releases use a different package from the installed stable app.
        val expectedPackageName = inputData.getString(EXTRA_EXPECTED_PACKAGE_NAME) ?: context.packageName
        // KNS <--

        if (url.isNullOrEmpty()) {
            return Result.failure()
        }

        setForegroundSafely()
        // KMK -->
        instance = WeakReference(this)
        // KMK <--

        return try {
            // KUN -->
            // KNS -->
            withIOContext { downloadApk(title, url, digest, releaseVersion, expectedPackageName) }
            // KNS <--
            Result.success(workDataOf(PROGRESS to 100, EXTRA_DOWNLOAD_URL to url))
            // KUN <--
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.failure()
        } finally {
            // KMK -->
            instance = null
            // KMK <--
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val notification = context.notificationBuilder(Notifications.CHANNEL_APP_UPDATE)
            .setContentTitle(context.stringResource(MR.strings.update_check_notification_update_available))
            .setContentText(context.stringResource(MR.strings.update_check_notification_download_in_progress))
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .build()

        return ForegroundInfo(
            Notifications.ID_APP_UPDATER,
            notification,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            },
        )
    }

    /**
     * Called to start downloading apk of new update
     *
     * @param url url location of file
     */
    // KUN -->
    // KNS --> Include the expected release tag for assets without a GitHub digest.
    private suspend fun downloadApk(
        title: String,
        url: String,
        digest: String? = null,
        releaseVersion: String? = null,
        expectedPackageName: String = context.packageName,
    ) = coroutineScope {
        // KNS <--
        // KUN <--
        // Show notification download starting.
        with(notifier) {
            onDownloadStarted(title)
                // KMK -->
                .show()
            // KMK <--
        }

        val progressListener = object : ProgressListener {
            // KMK -->
            // Total size of the downloading file, should be set when starting and kept over retries
            var totalSize = 0L
            // KMK <--

            // Progress of the download
            var savedProgress = 0

            // Keep track of the last notification sent to avoid posting too many.
            var lastTick = 0L

            override fun update(bytesRead: Long, contentLength: Long, done: Boolean) {
                // KMK -->
                val downloadedSize: Long
                if (totalSize == 0L) {
                    totalSize = contentLength
                    downloadedSize = bytesRead
                } else {
                    downloadedSize = totalSize - contentLength + bytesRead
                }
                // KMK <--
                val progress = (100 * (downloadedSize.toFloat() / totalSize)).toInt()
                val currentTime = System.currentTimeMillis()
                if (progress > savedProgress && currentTime - 200 > lastTick) {
                    savedProgress = progress
                    lastTick = currentTime
                    setProgressAsync(workDataOf(PROGRESS to progress, EXTRA_DOWNLOAD_URL to url))
                }
            }
        }

        try {
            // File where the apk will be saved.
            val apkFile = updateApk(context)

            // KMK -->
            // KUN -->
            network.downloadFileWithResume(url, apkFile, progressListener, expectedDigest = digest)
            // KUN <--
            // KNS --> A checksum alone does not establish that the file is this app's APK.
            val archiveInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageArchiveInfo(apkFile.absolutePath, 0)
            }
            if (archiveInfo?.packageName != expectedPackageName ||
                (digest.isNullOrBlank() && releaseVersion != null && !matchesUpdateVersion(archiveInfo.versionName, releaseVersion))
            ) {
                apkFile.delete()
                throw IOException("Downloaded file is not an APK for $expectedPackageName")
            }
            // KNS <--
            if (isStopped) {
                cancel()
                return@coroutineScope
            }
            // KMK <--

            notifier.cancel()
            // KMK -->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                startInstalling(apkFile, title)
            } else {
                // KMK <--
                notifier.promptInstall(apkFile.getUriCompat(context))
            }
        } catch (e: Exception) {
            xLogE("App update stopped:", e)
            // KUN -->
            val apkFile = updateApk(context)
            val expectedSha256 = Hash.extractSha256(digest)
            // KNS --> Keep error reporting working even if the corrupt file cannot be read.
            if (apkFile.isFile && digest != null &&
                (expectedSha256 == null || runCatching { !Hash.sha256(apkFile).equals(expectedSha256, ignoreCase = true) }.getOrDefault(true))
            ) {
                apkFile.delete()
            }
            // KNS <--
            // KUN <--
            val shouldCancel = e is CancellationException ||
                isStopped ||
                (e is StreamResetException && e.errorCode == ErrorCode.CANCEL)
            if (shouldCancel) {
                notifier.cancel()
            } else {
                notifier.onDownloadError(
                    url = url,
                    // KMK -->
                    error = e.message,
                    // KMK <--
                    // KUN -->
                    title = title,
                    digest = digest,
                    // KNS --> Preserve the preview package requirement for retry.
                    expectedPackageName = expectedPackageName,
                    // KNS <--
                    // KUN <--
                )
            }
            // KNS --> Report a failed worker run after displaying its retry notification.
            throw e
            // KNS <--
        }
    }

    // KMK -->
    @RequiresApi(31)
    private suspend fun startInstalling(file: File, title: String) {
        try {
            val packageInstaller = context.packageManager.packageInstaller
            val data = file.inputStream()

            val installParams = PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL,
            )
            installParams.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            val sessionId = packageInstaller.createSession(installParams)
            val session = packageInstaller.openSession(sessionId)
            session.openWrite("package", 0, -1).use { packageInSession ->
                data.copyTo(packageInSession)
            }

            val newIntent = Intent(context, AppUpdateBroadcast::class.java)
                .setAction(PACKAGE_INSTALLED_ACTION)
                .putExtra(EXTRA_FILE_URI, file.getUriCompat(context).toString())
                .putExtra(EXTRA_DOWNLOAD_TITLE, title)

            val pendingIntent = PendingIntent.getBroadcast(
                context,
                sessionId,
                newIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            val statusReceiver = pendingIntent.intentSender
            session.commit(statusReceiver)
            notifier.onInstalling(file.getUriCompat(context))
            withContext(Dispatchers.IO) {
                data.close()
            }
            // KUN --> was launchUI (GlobalScope); use the application scope instead.
            appScope.launch(Dispatchers.Main) {
                delay(1000)
                val hasNotification = context.notificationManager
                    .activeNotifications.any { it.id == Notifications.ID_APP_INSTALL }
                // If the package manager crashes for whatever reason (china phone)
                // set a timeout and let the user manually install
                if (packageInstaller.getSessionInfo(sessionId) == null && !hasNotification) {
                    notifier.cancelInstallNotification()
                    notifier.promptInstall(file.getUriCompat(context))
                }
            }
            // KUN <--
        } catch (error: Exception) {
            // Either install package can't be found (probably bots) or there's a security exception
            // with the download manager. Nothing we can workaround.
            context.toast(error.message)
            notifier.cancelInstallNotification()
            notifier.promptInstall(file.getUriCompat(context))
        }
    }
    // KMK <--

    companion object {
        const val TAG = "AppUpdateDownload"

        const val PROGRESS = "progress"

        // KMK -->
        const val PACKAGE_INSTALLED_ACTION =
            "${BuildConfig.APPLICATION_ID}.SESSION_SELF_API_PACKAGE_INSTALLED"
        internal const val EXTRA_FILE_URI = "${BuildConfig.APPLICATION_ID}.AppInstaller.FILE_URI"
        private const val SCHEDULED_RUN = "scheduled_run"
        // KMK <--

        const val EXTRA_DOWNLOAD_URL = "DOWNLOAD_URL"
        // KMK -->
        const val EXTRA_DOWNLOAD_TITLE = "DOWNLOAD_TITLE"
        // KMK <--
        // KUN -->
        const val EXTRA_DOWNLOAD_DIGEST = "DOWNLOAD_DIGEST"

        fun isRunning(): Boolean = instance?.get() != null
        // KUN <--
        // KNS -->
        const val EXTRA_EXPECTED_PACKAGE_NAME = "EXPECTED_PACKAGE_NAME"
        // KNS <--

        // KMK -->
        // KUN -->
        @Volatile
        // KUN <--
        private var instance: WeakReference<AppUpdateDownloadJob>? = null
        // KMK <--

        fun updateApk(context: Context): File = File(context.externalCacheDir, "update.apk")

        fun start(
            context: Context,
            url: String,
            title: String? = null,
            // KUN -->
            digest: String? = null,
            // KUN <--
            // KNS -->
            expectedPackageName: String? = null,
            // KNS <--
            // KMK -->
            scheduled: Boolean = false,
            // KMK <--
        ) {
            // KUN -->
            if (!updaterEnabled) return
            // KUN <--
            val data = Data.Builder()
            data.putString(EXTRA_DOWNLOAD_URL, url)
            data.putString(EXTRA_DOWNLOAD_TITLE, title)
            // KUN -->
            data.putString(EXTRA_DOWNLOAD_DIGEST, digest)
            // KUN <--
            // KNS -->
            data.putString(EXTRA_EXPECTED_PACKAGE_NAME, expectedPackageName)
            // KNS <--
            val request = OneTimeWorkRequestBuilder<AppUpdateDownloadJob>()
                .addTag(TAG)
                .apply {
                    // KMK -->
                    if (scheduled) {
                        data.putBoolean(SCHEDULED_RUN, true)
                        val restrictions = context.appGraph.exhPreferences.appShouldAutoUpdate.get()
                        val networkType = if (AppUpdatePolicy.DEVICE_NETWORK_NOT_METERED in restrictions) {
                            NetworkType.UNMETERED
                        } else {
                            NetworkType.CONNECTED
                        }
                        val networkRequestBuilder = NetworkRequest.Builder()
                        if (AppUpdatePolicy.DEVICE_ONLY_ON_WIFI in restrictions) {
                            networkRequestBuilder.addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                        }
                        if (AppUpdatePolicy.DEVICE_NETWORK_NOT_METERED in restrictions) {
                            networkRequestBuilder.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                        }
                        val constraints = Constraints.Builder()
                            // 'networkRequest' only applies to Android 9+, otherwise 'networkType' is used
                            .setRequiredNetworkRequest(networkRequestBuilder.build(), networkType)
                            .setRequiresCharging(AppUpdatePolicy.DEVICE_CHARGING in restrictions)
                            .setRequiresBatteryNotLow(true)
                            .build()

                        setConstraints(constraints)
                        setInitialDelay(10, TimeUnit.MINUTES)
                        setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.MINUTES)
                    } else {
                        setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                        // KMK <--
                        setConstraints(
                            Constraints(
                                requiredNetworkType = NetworkType.CONNECTED,
                            ),
                        )
                    }
                    setInputData(data.build())
                }
                .build()

            context.workManager.enqueueUniqueWork(TAG, ExistingWorkPolicy.REPLACE, request)
        }

        fun stop(context: Context) {
            context.workManager.cancelUniqueWork(TAG)
        }
    }
}
