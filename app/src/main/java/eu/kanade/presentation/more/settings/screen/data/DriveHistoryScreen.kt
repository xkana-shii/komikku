// KNS -->
package eu.kanade.presentation.more.settings.screen.data

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.presentation.components.AppBar
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.sync.SyncDataJob
import eu.kanade.tachiyomi.data.sync.drive.DriveDevice
import eu.kanade.tachiyomi.data.sync.drive.DriveFile
import eu.kanade.tachiyomi.data.sync.drive.DriveLogEntry
import eu.kanade.tachiyomi.data.sync.drive.savedAt
import eu.kanade.tachiyomi.data.sync.service.GoogleDriveSyncService
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import logcat.LogPriority
import mihon.core.navigation.LocalNavigator
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.ListGroupHeader
import tachiyomi.presentation.core.components.ScrollbarLazyColumn
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.LoadingScreen
import java.io.File
import java.io.IOException
import java.text.DateFormat
import java.util.Date

/** The older copies of the synced library in Google Drive, the devices that sync with it and what each sync changed. */
@Composable
fun DriveHistoryScreen() {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val model = metroViewModel<DriveHistoryViewModel>()
    val state by model.state.collectAsState()
    var opened by remember { mutableStateOf<DriveFile?>(null) }

    fun syncNow(prepare: () -> Unit) {
        scope.launch {
            if (SyncDataJob.isRunning(context)) {
                context.toast(SYMR.strings.sync_in_progress)
            } else {
                prepare()
                SyncDataJob.startNow(context, manual = true)
            }
        }
    }

    LaunchedEffect(Unit) { model.load() }

    opened?.let { copy ->
        CopyDialog(
            date = dateOf(copy.savedAt),
            onRestore = {
                opened = null
                syncNow { model.restore(copy) }
            },
            onDownload = {
                opened = null
                model.download(copy)
            },
            onDismissRequest = { opened = null },
        )
    }
    if (state.needsReplace) {
        ReplaceDialog(
            restoredBy = state.restoredBy,
            onReplace = { syncNow(model::approveReplace) },
            onMerge = { syncNow(model::mergeInstead) },
            onDismissRequest = model::postponeReplace,
        )
    }

    Scaffold(
        topBar = {
            AppBar(
                title = stringResource(KMR.strings.pref_drive_history),
                navigateUp = navigator::pop,
                scrollBehavior = it,
            )
        },
    ) { contentPadding ->
        val error = state.error
        if (error != null) {
            EmptyScreen(message = error)
            return@Scaffold
        }
        if (state.loading) {
            LoadingScreen()
            return@Scaffold
        }
        ScrollbarLazyColumn(contentPadding = contentPadding) {
            item { ListGroupHeader(stringResource(KMR.strings.drive_copies)) }
            if (state.copies.isEmpty()) {
                item { ListItem(headlineContent = { Text(stringResource(KMR.strings.drive_copies_empty)) }) }
            }
            items(state.copies, key = { "copy-${it.id}" }) { copy ->
                ListItem(
                    headlineContent = { Text(dateOf(copy.savedAt)) },
                    supportingContent = {
                        Text(android.text.format.Formatter.formatShortFileSize(context, copy.size))
                    },
                    modifier = Modifier.clickable { opened = copy },
                )
            }
            if (state.devices.isNotEmpty()) {
                item { ListGroupHeader(stringResource(KMR.strings.drive_devices)) }
            }
            items(state.devices, key = { "device-${it.id}" }) { device ->
                ListItem(
                    headlineContent = {
                        val isThis = device.id == state.deviceId
                        Text(if (isThis) stringResource(KMR.strings.drive_device_this, device.name) else device.name)
                    },
                    supportingContent = {
                        Text(stringResource(KMR.strings.drive_device_last_sync, dateOf(device.lastSync)))
                    },
                )
            }
            item { ListGroupHeader(stringResource(KMR.strings.drive_log)) }
            if (state.log.isEmpty()) {
                item { ListItem(headlineContent = { Text(stringResource(KMR.strings.drive_log_empty)) }) }
            }
            items(state.log) { entry ->
                ListItem(
                    headlineContent = { Text("${dateOf(entry.at)} • ${entry.deviceName}") },
                    supportingContent = { Text(entry.describe()) },
                )
            }
        }
    }
}

@Composable
private fun DriveLogEntry.describe(): String = when (kind) {
    DriveLogEntry.KIND_RESTORE -> stringResource(KMR.strings.drive_log_restored)
    DriveLogEntry.KIND_REPLACE -> stringResource(KMR.strings.drive_log_replaced)
    else -> stringResource(KMR.strings.drive_log_counts, added, updated, removed, received)
}

private fun dateOf(seconds: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(seconds * 1000))

@Composable
private fun CopyDialog(
    date: String,
    onRestore: () -> Unit,
    onDownload: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(KMR.strings.drive_copy_restore_title)) },
        text = { Text(stringResource(KMR.strings.drive_copy_restore_message, date)) },
        confirmButton = { TextButton(onClick = onRestore) { Text(stringResource(MR.strings.action_restore)) } },
        dismissButton = {
            TextButton(onClick = onDismissRequest) { Text(stringResource(MR.strings.action_cancel)) }
            TextButton(onClick = onDownload) { Text(stringResource(MR.strings.manga_download)) }
        },
    )
}

@Composable
private fun ReplaceDialog(
    restoredBy: String,
    onReplace: () -> Unit,
    onMerge: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    var confirmMerge by remember { mutableStateOf(false) }
    if (confirmMerge) {
        AlertDialog(
            onDismissRequest = { confirmMerge = false },
            title = { Text(stringResource(KMR.strings.drive_merge_title)) },
            text = { Text(stringResource(KMR.strings.drive_merge_message)) },
            confirmButton = { TextButton(onClick = onMerge) { Text(stringResource(KMR.strings.drive_merge_action)) } },
            dismissButton = {
                TextButton(onClick = { confirmMerge = false }) { Text(stringResource(MR.strings.action_cancel)) }
            },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(KMR.strings.drive_replace_title)) },
        text = {
            val device = restoredBy.ifEmpty { stringResource(KMR.strings.drive_replace_other_device) }
            Text(stringResource(KMR.strings.drive_replace_message, device))
        },
        confirmButton = { TextButton(onClick = onReplace) { Text(stringResource(KMR.strings.drive_replace_action)) } },
        dismissButton = {
            TextButton(onClick = onDismissRequest) { Text(stringResource(MR.strings.action_cancel)) }
            TextButton(onClick = { confirmMerge = true }) { Text(stringResource(KMR.strings.drive_merge_action)) }
        },
    )
}

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class)
internal class DriveHistoryViewModel(
    private val context: Context,
    private val syncPreferences: SyncPreferences,
    private val storageManager: StorageManager,
) : ViewModel() {
    val state: StateFlow<State>
        field = MutableStateFlow(
            State(
                deviceId = syncPreferences.uniqueDeviceID(),
                needsReplace = syncPreferences.drivePendingGeneration.get().isNotEmpty(),
                restoredBy = syncPreferences.driveRestoredBy.get(),
            ),
        )

    fun load() {
        viewModelScope.launchIO {
            try {
                val vault = GoogleDriveSyncService(context).openVault()
                val copies = vault.copies()
                val records = vault.records()
                state.update {
                    it.copy(loading = false, copies = copies, devices = records.devices, log = records.log, error = null)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to load the Google Drive history" }
                state.update {
                    it.copy(
                        loading = false,
                        error = e.message ?: context.stringResource(MR.strings.unknown_error),
                    )
                }
            }
        }
    }

    /** The next sync puts it back; see `SyncManager.replaceLibrary`. */
    fun restore(copy: DriveFile) = syncPreferences.driveCopyToRestore.set(copy.id)

    fun approveReplace() {
        syncPreferences.driveApprovedGeneration.set(syncPreferences.drivePendingGeneration.get())
        syncPreferences.drivePendingGeneration.delete()
        postponeReplace()
    }

    fun mergeInstead() {
        syncPreferences.driveGeneration.set(syncPreferences.drivePendingGeneration.get())
        syncPreferences.drivePendingGeneration.delete()
        syncPreferences.driveSeq.set(0)
        syncPreferences.drivePushedAt.set(0)
        postponeReplace()
    }

    fun postponeReplace() = state.update { it.copy(needsReplace = false) }

    fun download(copy: DriveFile) {
        viewModelScope.launchIO {
            val message = try {
                context.stringResource(KMR.strings.drive_copy_saved, save(copy))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to download an older copy" }
                context.stringResource(KMR.strings.drive_copy_save_failed, e.message.orEmpty())
            }
            withUIContext { context.toast(message) }
        }
    }

    /** The synced library is a normal backup file, so the copy can be restored like one too. */
    private suspend fun save(copy: DriveFile): String {
        val content = File.createTempFile("drive-copy", ".proto", context.cacheDir)
        try {
            GoogleDriveSyncService(context).openVault().downloadChecked(copy, content)
            val file = storageManager.getAutomaticBackupsDirectory()
                ?.createFile("${BuildConfig.APPLICATION_ID}_drive_${copy.savedAt}.tachibk")
                ?: throw IOException(context.stringResource(MR.strings.create_backup_file_error))
            file.openOutputStream().use { output -> content.inputStream().use { it.copyTo(output) } }
            return file.filePath ?: file.name.orEmpty()
        } finally {
            content.delete()
        }
    }

    @Immutable
    data class State(
        val deviceId: String,
        val needsReplace: Boolean,
        val restoredBy: String,
        val loading: Boolean = true,
        val copies: List<DriveFile> = emptyList(),
        val devices: List<DriveDevice> = emptyList(),
        val log: List<DriveLogEntry> = emptyList(),
        val error: String? = null,
    )
}
// KNS <--
