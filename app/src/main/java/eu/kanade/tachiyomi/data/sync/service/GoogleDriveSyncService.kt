package eu.kanade.tachiyomi.data.sync.service

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.google.api.client.auth.oauth2.TokenResponseException
import com.google.api.client.googleapis.auth.oauth2.GoogleAuthorizationCodeFlow
import com.google.api.client.googleapis.auth.oauth2.GoogleAuthorizationCodeTokenRequest
import com.google.api.client.googleapis.auth.oauth2.GoogleClientSecrets
import com.google.api.client.googleapis.auth.oauth2.GoogleCredential
import com.google.api.client.googleapis.auth.oauth2.GoogleTokenResponse
import com.google.api.client.http.javanet.NetHttpTransport
import com.google.api.client.json.gson.GsonFactory
import com.google.api.services.drive.Drive
import com.google.api.services.drive.DriveScopes
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.models.BackupDeletedItem
import eu.kanade.tachiyomi.data.sync.ITEM_KIND_SOURCE_CATEGORY
import eu.kanade.tachiyomi.data.sync.SyncNotifier
import eu.kanade.tachiyomi.data.sync.SyncStage
import eu.kanade.tachiyomi.data.sync.TOMBSTONE_CATEGORY
import eu.kanade.tachiyomi.data.sync.TOMBSTONE_CHAPTER
import eu.kanade.tachiyomi.data.sync.TOMBSTONE_HISTORY
import eu.kanade.tachiyomi.data.sync.TOMBSTONE_MANGA
import eu.kanade.tachiyomi.data.sync.drive.DriveBusyException
import eu.kanade.tachiyomi.data.sync.drive.DriveDamagedException
import eu.kanade.tachiyomi.data.sync.drive.DriveFile
import eu.kanade.tachiyomi.data.sync.drive.DriveSync
import eu.kanade.tachiyomi.data.sync.drive.DriveSyncRequest
import eu.kanade.tachiyomi.data.sync.drive.DriveVault
import eu.kanade.tachiyomi.data.sync.drive.GoogleDriveStorage
import eu.kanade.tachiyomi.data.sync.drive.TOMBSTONE_TRACKING
import eu.kanade.tachiyomi.data.sync.drive.categoryKey
import eu.kanade.tachiyomi.data.sync.drive.deletedDriveRows
import eu.kanade.tachiyomi.data.sync.drive.driveRowsOf
import eu.kanade.tachiyomi.data.sync.drive.generation
import eu.kanade.tachiyomi.data.sync.drive.restoredBy
import eu.kanade.tachiyomi.data.sync.drive.seq
import eu.kanade.tachiyomi.data.sync.fingerprintsFor
import eu.kanade.tachiyomi.data.sync.settingsCoverage
import eu.kanade.tachiyomi.data.sync.sourceCategoryItemKey
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import logcat.logcat
import mihon.app.di.appGraph
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.history.repository.PendingHistoryDeletion
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.sy.SYMR
import java.io.IOException

// KNS -->
/** What has to happen to this device's library before it can sync with Google Drive again. */
internal sealed interface DriveReplacement {
    /** The user picked an older copy to go back to, on every device. */
    class RestoreCopy(val copyId: String) : DriveReplacement

    /** Another device restored an older copy, and the user agreed to use it here too. */
    class UseRestored(val file: DriveFile) : DriveReplacement
}

/**
 * Syncs through a file in the user's Google Drive. There is no server, so this device merges with the rules SyncYomi's
 * server has (see [DriveSync]), and the checks around the file live in [DriveVault].
 */
internal class GoogleDriveSyncService(
    context: Context,
    json: Json,
    syncPreferences: SyncPreferences,
    private val googleDriveService: GoogleDriveService = GoogleDriveService(context, syncPreferences),
    private val historyRepository: HistoryRepository = context.appGraph.historyRepository,
    private val notifier: SyncNotifier? = null,
) : SyncService(context, json, syncPreferences) {
    constructor(context: Context) : this(context, Json, context.appGraph.syncPreferences)

    enum class DeleteSyncDataStatus {
        NOT_INITIALIZED,
        NO_FILES,
        SUCCESS,
        ERROR,
    }

    private val protoBuf: ProtoBuf = ProtoBuf
    private val mainName = "${context.stringResource(MR.strings.app_name)}_sync.proto.gz"

    /** Set by [needsFullSync] when the library has to be replaced instead of synced. */
    var replacement: DriveReplacement? = null
        private set

    /** The backup made before this sync, to also keep in the user's Drive. */
    var backup: UniFile? = null

    suspend fun openVault(): DriveVault {
        googleDriveService.refreshToken()
        val drive = googleDriveService.driveService
            ?: error(context.stringResource(SYMR.strings.google_drive_not_signed_in))
        return DriveVault(GoogleDriveStorage(drive), mainName, protoBuf, ::newStagedFile)
    }

    /**
     * Finds out where this device stands with the Drive file before the library is read for the upload. It always
     * uploads everything it holds.
     */
    override suspend fun needsFullSync(): Boolean {
        val main = openVault().main()
        val generation = main?.generation.orEmpty()
        val knownFile = syncPreferences.driveFileId.get()
        if (main == null || (knownFile.isNotEmpty() && main.id != knownFile) || main.seq < syncPreferences.driveSeq.get()) {
            logcat(LogPriority.INFO) { "Out of step with the Google Drive file, starting over with it" }
            syncPreferences.driveSeq.set(0)
            syncPreferences.drivePushedAt.set(0)
            syncPreferences.driveAppliedSettings.delete()
            if (knownFile.isNotEmpty()) syncPreferences.resetSyncedItems()
        }

        val copy = syncPreferences.driveCopyToRestore.get()
        if (copy.isNotEmpty()) {
            replacement = DriveReplacement.RestoreCopy(copy)
            return true
        }
        if (main == null || generation == syncPreferences.driveGeneration.get()) return true
        when {
            generation.isNotEmpty() && generation == syncPreferences.driveApprovedGeneration.get() ->
                replacement = DriveReplacement.UseRestored(main)
            // Nothing here could bring back what the restore undid
            syncPreferences.lastSyncTimestamp.get() == 0L || generation.isEmpty() ->
                syncPreferences.driveGeneration.set(generation)
            else -> {
                syncPreferences.driveRestoredBy.set(main.restoredBy)
                syncPreferences.drivePendingGeneration.set(generation)
                error(context.stringResource(KMR.strings.sync_drive_replace_needed))
            }
        }
        return true
    }

    override suspend fun doSync(
        syncData: SyncData,
        full: Boolean,
        itemsMode: Boolean,
        knownFields: String?,
    ): SyncResult {
        try {
            val local = stagedPayloadOf(syncData)
            val options = syncPreferences.getSyncSettings()
            notifier?.showStage(SyncStage.DOWNLOADING)
            val vault = openVault()

            val history = pendingHistory()
            val mangas = syncPreferences.pendingMangaDeletions()
            val chapters = syncPreferences.pendingChapterDeletions()
            val categories = syncPreferences.pendingDeletedCategoryUids.get()
            val sourceCategories = syncPreferences.pendingSourceCategoryDeletions()
            val trackers = syncPreferences.pendingUnlinkedTrackers()
            val pending = buildList {
                mangas.mapTo(this) { BackupDeletedItem(TOMBSTONE_MANGA, it.key, at = it.atSeconds ?: 0) }
                chapters.mapTo(this) { BackupDeletedItem(TOMBSTONE_CHAPTER, it.key, at = it.atSeconds ?: 0) }
                historyTombstones(history)
                    .mapTo(this) { BackupDeletedItem(TOMBSTONE_HISTORY, it.key, at = it.removedAtSeconds ?: 0) }
                categories.mapNotNull { it.toLongOrNull() }
                    .mapTo(this) { BackupDeletedItem(TOMBSTONE_CATEGORY, categoryKey(it)) }
                sourceCategories.mapTo(this) {
                    BackupDeletedItem(ITEM_KIND_SOURCE_CATEGORY, sourceCategoryItemKey(it.uid), at = it.atSeconds ?: 0)
                }
                trackers.mapTo(this) { BackupDeletedItem(TOMBSTONE_TRACKING, it) }
                addAll(deletedDriveRows(syncPreferences.driveRows.get(), driveRowsOf(local.metadata, protoBuf), options))
            }

            val result = DriveSync(
                vault = vault,
                protoBuf = protoBuf,
                newFile = ::newStagedFile,
                onMerge = { notifier?.showStage(SyncStage.READING) },
                beforeUpload = {
                    saveVisibleBackup(vault)
                    notifier?.showStage(SyncStage.SENDING)
                },
            ).run(
                DriveSyncRequest(
                    local = local,
                    options = options,
                    changedSettings = syncData.changedSettings,
                    syncedSettings = syncPreferences.syncedSettings()
                        .fingerprintsFor(options.settingsCoverage())
                        .orEmpty(),
                    pending = pending,
                    lastSeq = syncPreferences.driveSeq.get(),
                    compareAll = syncPreferences.driveSeq.get() == 0L || syncPreferences.fullSyncRequested.get(),
                    deviceId = syncData.deviceId,
                    generation = syncPreferences.driveGeneration.get(),
                ),
            )

            // The Drive file has them now. One queued while this ran stays for the next sync.
            syncPreferences.forgetDeletedManga(mangas.map { it.key })
            syncPreferences.forgetDeletedChapters(chapters.map { it.key })
            syncPreferences.forgetUnlinkedTrackers(trackers)
            history.map { it.id }.chunked(HISTORY_BATCH).forEach { historyRepository.clearPendingHistoryDeletion(it) }

            return SyncResult(
                backup = null,
                changed = true,
                protocolV2 = true,
                pendingDeletedCategories = categories,
                pendingDeletedSourceCategories = sourceCategories.mapTo(HashSet()) { it.uid.toString() },
                stagedBackup = result.answer,
                driveSync = result,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e) { "Google Drive sync failed" }
            return SyncResult(null, changed = false, protocolV2 = true, failure = e.withUserMessage(context))
        }
    }

    private suspend fun pendingHistory(): List<PendingHistoryDeletion> = buildList {
        while (true) {
            val rows = historyRepository.getPendingHistoryDeletions(HISTORY_BATCH, lastOrNull()?.id ?: 0)
            if (rows.isEmpty()) break
            addAll(rows)
        }
    }

    /** The backup on the device is the one that counts, so failing to copy it doesn't stop the sync. */
    private fun saveVisibleBackup(vault: DriveVault) {
        val file = backup ?: return
        val content = newStagedFile("drive-backup")
        try {
            notifier?.showStage(SyncStage.BACKING_UP)
            file.openInputStream().use { input -> content.outputStream().use { input.copyTo(it) } }
            vault.saveBackup(file.name.orEmpty(), content)
        } catch (e: IOException) {
            logcat(LogPriority.WARN, throwable = e) { "Failed to save the backup to Google Drive" }
        } finally {
            content.delete()
        }
    }

    suspend fun deleteSyncDataFromGoogleDrive(): DeleteSyncDataStatus {
        if (googleDriveService.driveService == null) {
            logcat(LogPriority.ERROR) { "Google Drive service not initialized" }
            return DeleteSyncDataStatus.NOT_INITIALIZED
        }
        return withIOContext {
            try {
                if (openVault().purge()) DeleteSyncDataStatus.SUCCESS else DeleteSyncDataStatus.NO_FILES
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                this@GoogleDriveSyncService.logcat(LogPriority.ERROR, throwable = e) {
                    "Error occurred while interacting with Google Drive"
                }
                DeleteSyncDataStatus.ERROR
            }
        }
    }

    private companion object {
        const val HISTORY_BATCH = 500
    }
}

/** The failures with something for the user to do say so in their own words. */
internal fun Exception.withUserMessage(context: Context): Exception = when (this) {
    is DriveDamagedException -> IOException(context.stringResource(KMR.strings.sync_drive_damaged), this)
    is DriveBusyException -> IOException(context.stringResource(KMR.strings.sync_drive_busy), this)
    else -> this
}
// KNS <--

@Inject
@SingleIn(AppScope::class)
class GoogleDriveService(
    private val context: Context,
    private val syncPreferences: SyncPreferences,
) {
    var driveService: Drive? = null
    companion object {
        const val REDIRECT_URI = "eu.kanade.google.oauth:/oauth2redirect"
    }

    init {
        initGoogleDriveService()
    }

    /**
     * Initializes the Google Drive service by obtaining the access token and refresh token from the SyncPreferences
     * and setting up the service using the obtained tokens.
     */
    private fun initGoogleDriveService() {
        val accessToken = syncPreferences.googleDriveAccessToken.get()
        val refreshToken = syncPreferences.googleDriveRefreshToken.get()

        if (accessToken == "" || refreshToken == "") {
            driveService = null
            return
        }

        setupGoogleDriveService(accessToken, refreshToken)
    }

    /**
     * Launches an Intent to open the user's default browser for Google Drive sign-in.
     * The Intent carries the authorization URL, which prompts the user to sign in
     * and grant the application permission to access their Google Drive account.
     * @return An Intent configured to launch a browser for Google Drive OAuth sign-in.
     */
    fun getSignInIntent(): Intent {
        val authorizationUrl = generateAuthorizationUrl()

        return Intent(Intent.ACTION_VIEW).apply {
            data = Uri.parse(authorizationUrl)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Generates the authorization URL required for the user to grant the application
     * permission to access their Google Drive account.
     * Sets the approval prompt to "force" to ensure that the user is always prompted to grant access,
     * even if they have previously granted access.
     * @return The authorization URL.
     */
    private fun generateAuthorizationUrl(): String {
        val jsonFactory: GsonFactory = GsonFactory.getDefaultInstance()
        val secrets = GoogleClientSecrets.load(
            jsonFactory,
            context.assets.open("client_secrets.json").reader(),
        )

        val flow = GoogleAuthorizationCodeFlow.Builder(
            NetHttpTransport(),
            jsonFactory,
            secrets,
            listOf(DriveScopes.DRIVE_FILE, DriveScopes.DRIVE_APPDATA),
        ).setAccessType("offline").build()

        return flow.newAuthorizationUrl()
            .setRedirectUri(REDIRECT_URI)
            .setApprovalPrompt("force")
            .build()
    }
    internal suspend fun refreshToken() = withIOContext {
        val refreshToken = syncPreferences.googleDriveRefreshToken.get()

        val jsonFactory: GsonFactory = GsonFactory.getDefaultInstance()
        val secrets = GoogleClientSecrets.load(
            jsonFactory,
            context.assets.open("client_secrets.json").reader(),
        )

        val credential = GoogleCredential.Builder()
            .setJsonFactory(jsonFactory)
            .setTransport(NetHttpTransport())
            .setClientSecrets(secrets)
            .build()

        if (refreshToken == "") {
            throw Exception(context.stringResource(SYMR.strings.google_drive_not_signed_in))
        }

        credential.refreshToken = refreshToken

        try {
            credential.refreshToken()
            val newAccessToken = credential.accessToken
            // Save the new access token
            syncPreferences.googleDriveAccessToken.set(newAccessToken)
            setupGoogleDriveService(newAccessToken, credential.refreshToken)
        } catch (e: TokenResponseException) {
            if (e.details.error == "invalid_grant") {
                // The refresh token is invalid, prompt the user to sign in again
                this@GoogleDriveService.logcat(LogPriority.ERROR, throwable = e) {
                    "Refresh token is invalid, prompt user to sign in again"
                }
                throw e.message?.let { Exception(it, e) } ?: Exception("Unknown error", e)
            } else {
                // Token refresh failed; handle this situation
                this@GoogleDriveService.logcat(LogPriority.ERROR) { "Failed to refresh access token ${e.message}" }
                this@GoogleDriveService.logcat(LogPriority.ERROR) { "Google Drive sync will be disabled" }
                throw e.message?.let { Exception(it, e) } ?: Exception("Unknown error", e)
            }
        } catch (e: IOException) {
            // Token refresh failed; handle this situation
            this@GoogleDriveService.logcat(LogPriority.ERROR, throwable = e) { "Failed to refresh access token" }
            this@GoogleDriveService.logcat(LogPriority.ERROR) { "Google Drive sync will be disabled" }
            throw e.message?.let { Exception(it, e) } ?: Exception("Unknown error", e)
        }
    }

    /**
     * Sets up the Google Drive service using the provided access token and refresh token.
     * @param accessToken The access token obtained from the SyncPreferences.
     * @param refreshToken The refresh token obtained from the SyncPreferences.
     */
    private fun setupGoogleDriveService(accessToken: String, refreshToken: String) {
        val jsonFactory: GsonFactory = GsonFactory.getDefaultInstance()
        val secrets = GoogleClientSecrets.load(
            jsonFactory,
            context.assets.open("client_secrets.json").reader(),
        )

        val credential = GoogleCredential.Builder()
            .setJsonFactory(jsonFactory)
            .setTransport(NetHttpTransport())
            .setClientSecrets(secrets)
            .build()

        credential.accessToken = accessToken
        credential.refreshToken = refreshToken

        driveService = Drive.Builder(
            NetHttpTransport(),
            jsonFactory,
            credential,
        ).setApplicationName(context.stringResource(MR.strings.app_name))
            .build()
    }

    /**
     * Handles the authorization code returned after the user has granted the application permission to access their
     * Google Drive account.
     * It obtains the access token and refresh token using the authorization code, saves the tokens to the
     * SyncPreferences, sets up the Google Drive service using the obtained tokens, and initializes the service.
     * @param authorizationCode The authorization code obtained from the OAuthCallbackServer.
     * @param activity The current activity.
     * @param onSuccess A callback function to be called on successful authorization.
     * @param onFailure A callback function to be called on authorization failure.
     */
    fun handleAuthorizationCode(
        authorizationCode: String,
        activity: Activity,
        onSuccess: () -> Unit,
        onFailure: (String) -> Unit,
    ) {
        val jsonFactory: GsonFactory = GsonFactory.getDefaultInstance()
        val secrets = GoogleClientSecrets.load(
            jsonFactory,
            context.assets.open("client_secrets.json").reader(),
        )

        val tokenResponse: GoogleTokenResponse = GoogleAuthorizationCodeTokenRequest(
            NetHttpTransport(),
            jsonFactory,
            secrets.installed.clientId,
            secrets.installed.clientSecret,
            authorizationCode,
            REDIRECT_URI,
        ).setGrantType("authorization_code").execute()

        try {
            // Save the access token and refresh token
            val accessToken = tokenResponse.accessToken
            val refreshToken = tokenResponse.refreshToken

            // Save the tokens to SyncPreferences
            syncPreferences.googleDriveAccessToken.set(accessToken)
            syncPreferences.googleDriveRefreshToken.set(refreshToken)

            setupGoogleDriveService(accessToken, refreshToken)
            initGoogleDriveService()

            activity.runOnUiThread {
                onSuccess()
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e) { "Failed to handle authorization code" }
            activity.runOnUiThread {
                onFailure(e.localizedMessage ?: "Unknown error")
            }
        }
    }
}
