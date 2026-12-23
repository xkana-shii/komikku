package eu.kanade.tachiyomi.data.sync.service

import android.content.Context
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.sync.SyncNotifier
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.PUT
import eu.kanade.tachiyomi.network.await
import exh.log.xLogD
import exh.log.xLogE
import exh.log.xLogI
import exh.log.xLogW
import komikun.sync.InvalidStagedBackupException
import komikun.sync.MAX_SYNC_WIRE_BYTES
import komikun.sync.StagedBackup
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

// KUN -->
// internal so the internal StagedBackup can appear in these signatures
internal class WebDavSyncService(
    context: Context,
    json: Json,
    syncPreferences: SyncPreferences,
    private val notifier: SyncNotifier,
    // KUN -->
    // Metro DI: the shared ProtoBuf singleton replaces the old `Injekt.get()` default.
    private val protoBuf: ProtoBuf = ProtoBuf,
    // KUN <--
) : SyncService(context, json, syncPreferences) {
// KUN <--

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

            // KUN -->
            // Streaming merge: neither side's library is held in memory, the merged payload is
            // staged. A caller that still carries the local payload in memory has it staged for
            // the merge and the temp file is cleaned up by the merge.
            val finalSyncData = if (remoteData != null) {
                assert(etag.isNotEmpty()) { "ETag should never be empty if remote data is not null" }
                xLogD("Try update remote data with ETag(%s)", etag)
                try {
                    mergeStagedSyncData(
                        syncData,
                        SyncData(stagedBackup = remoteData),
                        newStagedFile("webdav-merged"),
                    )
                } finally {
                    // The pulled remote payload is spent once the merge has read it.
                    remoteData.close()
                }
            } else {
                xLogD("Try overwrite remote data with ETag(%s)", etag)
                SyncData(
                    deviceId = syncData.deviceId,
                    stagedBackup = syncData.stagedBackup ?: stagedPayloadOf(syncData),
                )
            }

            try {
                pushSyncData(finalSyncData, etag)
            } catch (e: Throwable) {
                // The push failed: close the payload this run staged — but never the caller's own.
                // Throwable, not Exception: an OutOfMemoryError must not leak the temp file either.
                if (finalSyncData.stagedBackup !== syncData.stagedBackup) finalSyncData.stagedBackup?.close()
                throw e
            }
            // WebDAV has no delta protocol, so it always uploads (and restores) the whole library.
            // The merged (or echoed) staged payload is the result; a run with no remote payload
            // only pushed the local one back, so the caller can skip the restore.
            return SyncResult(
                backup = null,
                changed = remoteData != null,
                protocolV2 = false,
                stagedBackup = finalSyncData.stagedBackup,
                localEcho = remoteData == null,
            )
            // KUN <--
        } catch (e: Exception) {
            xLogE("WebDAV sync error:", e)
            notifier.showSyncError(e.message)
            // KUN -->
            // The cause travels so the worker can tell a connectivity failure from a final one.
            return SyncResult(null, changed = false, protocolV2 = false, failure = e)
            // KUN <--
        }
    }

    // KUN -->
    /**
     * The remote payload as a staged file, or null when the server has nothing (or invalid) to
     * merge with. The wire body is streamed to a temp file under the cap and staged from there;
     * neither the whole payload nor an uncapped error body is ever read into memory.
     */
    private suspend fun pullSyncData(): Pair<StagedBackup?, String> {
        if (!validateSettings()) return Pair(null, "")

        // KUN -->
        // WebDAV stores the full backup. We must always download the remote backup so that
        // local and remote data can be merged before pushing. If we sent If-None-Match and received
        // 304 Not Modified, we would have no remote data to merge and would wipe remote changes.
        val headersBuilder = Headers.Builder().add("Authorization", credentials)
        // KUN <--

        val requestUrl = buildWebDavFileUrl()
        val request = GET(requestUrl, headers = headersBuilder.build())
        client.newCall(request).await().use { response ->
            if (response.code == HttpStatus.SC_NOT_MODIFIED || response.code == HttpStatus.SC_NOT_FOUND) {
                return Pair(null, "")
            }
            if (!response.isSuccessful) {
                // KUN -->
                // Only the capped preview of the error body is read, never the whole body.
                val body = response.peekBody(BODY_LIMIT_BYTES).string()
                // KUN <--
                throw WebDavException("Failed to download: $body")
            }
            val newETag = response.headers["ETag"]?.trim('"') ?: ""
            val wireFile = newStagedFile("webdav-pull")
            // Stream the wire payload to disk first: a transport, disk or cap failure propagates
            // out of pullSyncData, because a half-downloaded or oversized payload must never be
            // reported as "the remote has nothing to merge with" — doSync would then overwrite the
            // remote with the local library. Only the decode of a fully downloaded payload can
            // mean "invalid content".
            try {
                writeResponseBodyToFile(response, wireFile, MAX_SYNC_WIRE_BYTES)
            } catch (e: Throwable) {
                wireFile.delete()
                throw e
            }
            val remoteFile = try {
                newStagedFile("webdav-remote")
            } catch (e: Throwable) {
                // A failed temp creation propagates like the stream did; the wire file dies with it.
                wireFile.delete()
                throw e
            }
            try {
                val staged = StagedBackup.fromWireFile(wireFile, remoteFile, protoBuf)
                return Pair(staged, newETag)
            } catch (e: InvalidStagedBackupException) {
                // Only invalid remote content means "the remote has nothing to merge with", so the
                // run may overwrite it. Every other failure — a cap over, a transport or disk
                // error, an OutOfMemoryError — propagates instead: reporting those as "nothing"
                // would let doSync overwrite the remote with the local library on the strength of
                // a download that never produced valid content.
                remoteFile.delete()
                xLogE("Invalid backup format:", e)
                return Pair(null, "")
            } catch (e: Throwable) {
                remoteFile.delete()
                throw e
            } finally {
                // fromWireFile deletes the wire file on success; every other path owns it.
                wireFile.delete()
            }
        }
    }
    // KUN <--

    // KUN -->
    private suspend fun pushSyncData(finalSyncData: SyncData, eTag: String) {
        val staged = finalSyncData.stagedBackup ?: return

        if (!validateSettings()) return

        // KUN -->
        // Stream the backup instead of materialising the whole library in one byte array, like the
        // other sync services. BackupRequestBody keeps WebDAV's raw (non-gzip) protobuf encoding
        // and turns an OutOfMemoryError while writing into an IOException. The staged file's raw
        // bytes are exactly this body's encoding; an empty payload (no entries, no metadata) is
        // refused like before.
        val body = try {
            BackupRequestBody(staged, protoBuf)
        } catch (e: OutOfMemoryError) {
            throw IOException("Not enough memory to sync this library", e)
        }
        if (body.isEmpty) {
            throw IllegalStateException(context.stringResource(MR.strings.empty_backup_error))
        }
        // KUN <--
        val headersBuilder = Headers.Builder().add("Authorization", credentials)
        if (eTag.isNotEmpty()) headersBuilder.add("If-Match", eTag)

        val requestUrl = buildWebDavFileUrl()
        val request = PUT(requestUrl, headers = headersBuilder.build(), body = body)
        // KUN -->
        // Close the answer: an error branch throws without consuming the body, and an unclosed
        // response leaks its connection.
        client.newCall(request).await().use { response ->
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
                    // KUN -->
                    // Only the capped preview of the error body is read, never the whole body.
                    val bodyStr = response.peekBody(BODY_LIMIT_BYTES).string()
                    // KUN <--
                    throw WebDavException("Upload failed: $bodyStr")
                }
            }
        }
        // KUN <--
    }
    // KUN <--
}
