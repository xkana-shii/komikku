// KNS -->
package eu.kanade.tachiyomi.data.sync

import android.content.Context
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import kotlinx.coroutines.CancellationException
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.i18n.kmk.KMR
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val PREFIX = "${BuildConfig.APPLICATION_ID}_presync_"
private const val EXTENSION = ".tachibk"
private const val DAY_LENGTH = "yyyy-MM-dd".length
private const val MAX_RECENT = 10
private const val MAX_DAYS = 7

/** Saves the library to a normal backup file before a sync touches it. */
@Inject
class PreSyncBackup(
    private val context: Context,
    private val storageManager: StorageManager,
    private val backupCreatorFactory: BackupCreator.Factory,
) {
    /** The saved file. Throws with a message for the user when it can't be saved, so the sync must not go on. */
    suspend fun create(): UniFile {
        val folder = storageManager.getAutomaticBackupsDirectory()
            ?: throw IllegalStateException(context.stringResource(KMR.strings.sync_backup_no_folder))
        val date = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.ENGLISH).format(Date())
        val file = folder.createFile("$PREFIX$date$EXTENSION")
            ?: throw IllegalStateException(context.stringResource(KMR.strings.sync_backup_no_folder))
        try {
            backupCreatorFactory.create(isAutoBackup = false).backup(file.uri, BackupOptions(), announce = false)
        } catch (e: CancellationException) {
            file.delete()
            throw e
        } catch (e: Exception) {
            file.delete()
            // Not passed on as the cause: it would be taken for a lost connection and retried at once
            logcat(LogPriority.ERROR, e) { "Failed to back up before syncing" }
            error(context.stringResource(KMR.strings.sync_backup_failed, e.message.orEmpty()))
        }
        // Only once the new one is safely written
        val saved = folder.listFiles().orEmpty().filter { isPreSyncBackup(it.name.orEmpty()) }
        val kept = preSyncBackupsToKeep(saved.map { it.name.orEmpty() })
        saved.filter { it.name !in kept }.forEach { it.delete() }
        return file
    }
}

internal fun isPreSyncBackup(name: String): Boolean = name.startsWith(PREFIX) && name.endsWith(EXTENSION)

/**
 * The newest 10, plus the newest one of each of the last 7 days that have any: with frequent automatic syncs the last
 * 10 can all be from after something went wrong.
 */
internal fun preSyncBackupsToKeep(names: List<String>): Set<String> {
    val newestFirst = names.filter(::isPreSyncBackup).sortedDescending()
    val daily = newestFirst.distinctBy { it.removePrefix(PREFIX).take(DAY_LENGTH) }.take(MAX_DAYS)
    return (newestFirst.take(MAX_RECENT) + daily).toSet()
}
// KNS <--
