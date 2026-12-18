package eu.kanade.tachiyomi.data.sync.service

import android.content.Context
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.sync.SyncNotifier
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.PUT
import eu.kanade.tachiyomi.network.await
import exh.log.xLogD
import exh.log.xLogE
import exh.log.xLogI
import exh.log.xLogW
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import okhttp3.ConnectionPool
import okhttp3.Credentials
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.http.HttpStatus
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import java.io.IOException
import java.util.concurrent.TimeUnit

class WebDavSyncService(
    context: Context,
    json: Json,
    syncPreferences: SyncPreferences,
    private val notifier: SyncNotifier,
    // KUN -->
    // Metro DI: the shared ProtoBuf singleton replaces the old `Injekt.get()` default.
    private val protoBuf: ProtoBuf = ProtoBuf,
    // KUN <--
) : SyncService(context, json, syncPreferences) {

    private class WebDavException(message: String?) : Exception(message)

    private val url: String = syncPreferences.webDavUrl.get().trim()
    private val folder: String = syncPreferences.webDavFolder.get().trim('/')
    private val username: String = syncPreferences.webDavUsername.get().trim()
    private val password: String = syncPreferences.webDavPassword.get()
    private val credentials: String = Credentials.basic(username, password)

    private fun buildWebDavFileUrl(fileName: String = "backup.proto"): String {
        val cleanBase = url.trimEnd('/')
        return if (folder.isNotEmpty()) "$cleanBase/$folder/$fileName" else "$cleanBase/$fileName"
    }

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .connectionPool(ConnectionPool(5, 5, TimeUnit.MINUTES))
            .build()
    }

    private fun validateSettings(): Boolean {
        if (url.isEmpty() || !url.startsWith("http")) {
            notifier.showSyncError("Invalid WebDAV URL. Please check your settings.")
            return false
        }
        if (username.isBlank() || password.isBlank()) {
            notifier.showSyncError("Username or password cannot be empty.")
            return false
        }
        return true
    }

    private suspend fun ensureFolderExists() {
        if (folder.isEmpty()) return
        if (!validateSettings()) return
        val baseUrl = url.trimEnd('/')
        val folderParts = folder.split('/').filter { it.isNotEmpty() }
        if (folderParts.isEmpty()) return

        var currentPath = baseUrl
        for (part in folderParts) {
            currentPath = "$currentPath/$part"
            if (!createSingleFolder(currentPath)) {
                throw WebDavException("Failed to create folder: $currentPath")
            }
        }
    }

    private suspend fun createSingleFolder(folderUrl: String): Boolean {
        val request = Request.Builder()
            .url(folderUrl)
            .method("MKCOL", null)
            .header("Authorization", credentials)
            .header("Content-Length", "0")
            .build()

        val response = client.newCall(request).await()
        val success = response.isSuccessful || response.code == 405 || response.code == 409
        response.close()
        return success
    }

    override suspend fun doSync(
        syncData: SyncData,
        full: Boolean,
        itemsMode: Boolean,
        // KUN -->
        knownFields: String?,
        // KUN <--
    ): SyncResult {
        ensureFolderExists()
        try {
            val (remoteData, etag) = pullSyncData()

            val finalSyncData = if (remoteData != null) {
                assert(etag.isNotEmpty()) { "ETag should never be empty if remote data is not null" }
                xLogD("Try update remote data with ETag(%s)", etag)
                mergeSyncData(syncData, remoteData)
            } else {
                xLogD("Try overwrite remote data with ETag(%s)", etag)
                syncData
            }

            pushSyncData(finalSyncData, etag)
            // KUN -->
            // WebDAV has no delta protocol, so it always uploads (and restores) the whole library.
            return SyncResult(finalSyncData.backup, changed = remoteData != null, protocolV2 = false)
            // KUN <--
        } catch (e: Exception) {
            xLogE("WebDAV sync error:", e)
            notifier.showSyncError(e.message)
            // KUN -->
            return SyncResult(null, changed = false, protocolV2 = false)
            // KUN <--
        }
    }

    private suspend fun pullSyncData(): Pair<SyncData?, String> {
        if (!validateSettings()) return Pair(null, "")

        // KUN -->
        // WebDAV stores the full backup. We must always download the remote backup so that
        // local and remote data can be merged before pushing. If we sent If-None-Match and received
        // 304 Not Modified, we would have no remote data to merge and would wipe remote changes.
        val headersBuilder = Headers.Builder().add("Authorization", credentials)
        // KUN <--

        val requestUrl = buildWebDavFileUrl()
        val request = GET(requestUrl, headers = headersBuilder.build())
        val response = client.newCall(request).await()

        return when (response.code) {
            HttpStatus.SC_NOT_MODIFIED, HttpStatus.SC_NOT_FOUND -> Pair(null, "")
            else -> {
                if (response.isSuccessful) {
                    val newETag = response.headers["ETag"]?.trim('"') ?: ""
                    val bytes = response.body.byteStream().use { it.readBytes() }
                    try {
                        val backup = protoBuf.decodeFromByteArray(Backup.serializer(), bytes)
                        Pair(SyncData(backup = backup), newETag)
                    } catch (e: Exception) {
                        xLogE("Invalid backup format:", e)
                        Pair(null, "")
                    }
                } else {
                    val body = response.body.string()
                    throw WebDavException("Failed to download: $body")
                }
            }
        }
    }

    private suspend fun pushSyncData(syncData: SyncData, eTag: String) {
        val backup = syncData.backup ?: return

        if (!validateSettings()) return

        // KUN -->
        // Stream the backup instead of materialising the whole library in one byte array, like the
        // other sync services. BackupRequestBody keeps WebDAV's raw (non-gzip) protobuf encoding and
        // turns an OutOfMemoryError while writing into an IOException.
        val body = try {
            BackupRequestBody(backup, protoBuf)
        } catch (e: OutOfMemoryError) {
            throw IOException("Not enough memory to sync this library", e)
        }
        if (body.metaBytes.isEmpty() && backup.backupManga.isEmpty()) {
            throw IllegalStateException(context.stringResource(MR.strings.empty_backup_error))
        }
        // KUN <--
        val headersBuilder = Headers.Builder().add("Authorization", credentials)
        if (eTag.isNotEmpty()) headersBuilder.add("If-Match", eTag)

        val requestUrl = buildWebDavFileUrl()
        val request = PUT(requestUrl, headers = headersBuilder.build(), body = body)
        val response = client.newCall(request).await()

        when {
            response.isSuccessful -> {
                val newETag = response.headers["ETag"]?.trim('"') ?: ""
                if (newETag.isNotEmpty()) syncPreferences.lastSyncEtag.set(newETag)
                xLogI("WebDAV sync completed")
            }
            response.code == HttpStatus.SC_PRECONDITION_FAILED -> {
                val message = "Sync conflict detected. Another device may have updated the remote backup. " +
                    "Please retry syncing or check your WebDAV folder."
                xLogW(message)
                notifier.showSyncError(message)
                // KUN -->
                throw WebDavException(message)
                // KUN <--
            }
            else -> {
                val bodyStr = response.body.string()
                throw WebDavException("Upload failed: $bodyStr")
            }
        }
    }
}
