// KNS -->
package eu.kanade.tachiyomi.data.sync.drive

import com.google.api.client.googleapis.json.GoogleJsonResponseException
import com.google.api.client.http.FileContent
import com.google.api.client.http.HttpHeaders
import com.google.api.services.drive.Drive
import eu.kanade.tachiyomi.data.sync.isPreSyncBackup
import eu.kanade.tachiyomi.data.sync.service.copyInputStreamToFile
import komikun.sync.MAX_SYNC_WIRE_BYTES
import java.io.File
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale
import com.google.api.services.drive.model.File as GoogleFile

private const val FILE_FIELDS = "id, name, createdTime, modifiedTime, size, md5Checksum, appProperties"
private const val MIME_FOLDER = "application/vnd.google-apps.folder"
private const val MIME_BINARY = "application/octet-stream"
private const val HTTP_NOT_FOUND = 404

internal class DriveFile(
    val id: String,
    val name: String,
    val createdAt: Long = 0,
    val modifiedAt: Long = 0,
    val size: Long = 0,
    val md5: String? = null,
    val properties: Map<String, String> = emptyMap(),
)

/** The few things a sync asks of Google Drive. Every call throws when it fails, so a failure never looks like "no file". */
internal interface DriveStorage {
    /** Google's clock in seconds, as of the last [list]. */
    val now: Long

    /** Everything in this app's hidden folder. */
    fun list(): List<DriveFile>

    fun download(id: String, target: File)

    /** Writes [content] over [id], or as a new file when that is null. */
    fun upload(id: String?, name: String, content: File, properties: Map<String, String>): DriveFile

    fun copy(id: String, name: String, properties: Map<String, String>)

    fun delete(id: String)

    /** Puts [content] in a normal folder of the user's Drive and keeps the files there that [keep] picks by name. */
    fun saveVisible(folder: String, name: String, content: File, keep: (List<String>) -> Set<String>)
}

internal class GoogleDriveStorage(private val drive: Drive) : DriveStorage {
    override var now: Long = System.currentTimeMillis() / 1000
        private set

    override fun list(): List<DriveFile> {
        val files = mutableListOf<DriveFile>()
        var page: String? = null
        do {
            val request = drive.files().list()
                .setSpaces("appDataFolder")
                .setQ("trashed = false")
                .setPageSize(1000)
                .setPageToken(page)
                .setFields("nextPageToken, files($FILE_FIELDS)")
            val result = request.execute()
            request.lastResponseHeaders?.serverTime()?.let { now = it }
            result.files.orEmpty().mapTo(files) { it.toDriveFile() }
            page = result.nextPageToken
        } while (page != null)
        return files
    }

    override fun download(id: String, target: File) {
        drive.files().get(id).executeMediaAsInputStream().use { inputStream ->
            copyInputStreamToFile(inputStream, target, MAX_SYNC_WIRE_BYTES)
        }
    }

    override fun upload(id: String?, name: String, content: File, properties: Map<String, String>): DriveFile {
        val metadata = GoogleFile().setName(name).setMimeType(MIME_BINARY).setAppProperties(properties)
        val media = FileContent(MIME_BINARY, content)
        val uploaded = if (id == null) {
            metadata.parents = listOf("appDataFolder")
            drive.files().create(metadata, media).setFields(FILE_FIELDS).execute()
        } else {
            drive.files().update(id, metadata, media).setFields(FILE_FIELDS).execute()
        }
        return uploaded.toDriveFile()
    }

    override fun copy(id: String, name: String, properties: Map<String, String>) {
        val metadata = GoogleFile().setName(name).setParents(listOf("appDataFolder")).setAppProperties(properties)
        drive.files().copy(id, metadata).execute()
    }

    override fun delete(id: String) {
        try {
            drive.files().delete(id).execute()
        } catch (e: GoogleJsonResponseException) {
            // Another device deleted it first
            if (e.statusCode != HTTP_NOT_FOUND) throw e
        }
    }

    override fun saveVisible(folder: String, name: String, content: File, keep: (List<String>) -> Set<String>) {
        val folderId = drive.files().list()
            .setQ("name = '${folder.replace("'", "\\'")}' and mimeType = '$MIME_FOLDER' and trashed = false")
            .setFields("files(id)")
            .execute()
            .files
            ?.firstOrNull()
            ?.id
            ?: drive.files().create(GoogleFile().setName(folder).setMimeType(MIME_FOLDER)).setFields("id").execute().id
        val metadata = GoogleFile().setName(name).setMimeType(MIME_BINARY).setParents(listOf(folderId))
        drive.files().create(metadata, FileContent(MIME_BINARY, content)).setFields("id").execute()

        // This app only sees files it made itself here, so nothing the user put in the folder can be deleted
        val saved = drive.files().list()
            .setQ("'$folderId' in parents and trashed = false")
            .setPageSize(1000)
            .setFields("files(id, name)")
            .execute()
            .files
            .orEmpty()
        val kept = keep(saved.map { it.name })
        saved.filter { it.name !in kept && isPreSyncBackup(it.name) }.forEach { delete(it.id) }
    }

    private fun GoogleFile.toDriveFile() = DriveFile(
        id = id,
        name = name.orEmpty(),
        createdAt = createdTime?.value ?: 0,
        modifiedAt = modifiedTime?.value ?: 0,
        size = getSize() ?: 0,
        md5 = md5Checksum,
        properties = appProperties.orEmpty(),
    )

    private fun HttpHeaders.serverTime(): Long? = try {
        date?.let { SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).parse(it) }?.time?.div(1000)
    } catch (e: ParseException) {
        null
    }
}
// KNS <--
