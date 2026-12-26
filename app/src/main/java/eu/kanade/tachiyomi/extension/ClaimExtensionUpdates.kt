// KNS -->
package eu.kanade.tachiyomi.extension

import android.os.Build
import eu.kanade.domain.base.BasePreferences.ExtensionInstaller
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.model.InstallStep
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import java.util.concurrent.atomic.AtomicBoolean

/** Updates without confirmation exist since Android 12. */
val supportsUpdatesWithoutUserAction get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/** Whether extensions installed with this installer end up with this app as their recorded installer. */
val ExtensionInstaller.recordsThisAppAsInstaller
    get() = this == ExtensionInstaller.PACKAGEINSTALLER || this == ExtensionInstaller.SHIZUKU

/** The extensions the system still asks about on every update. Private ones never go through the system. */
internal fun List<Extension.Installed>.askingBeforeUpdate(
    canUpdateWithoutUserAction: (String) -> Boolean,
): List<Extension.Installed> = filter { it.isShared && !canUpdateWithoutUserAction(it.pkgName) }

/**
 * Reinstalls every package and waits for all of them. Declining one confirmation cancels the others, so
 * nobody has to dismiss a prompt for each extension to get out.
 */
internal suspend fun reinstallUntilDeclined(
    pkgNames: List<String>,
    reinstall: (String) -> Flow<InstallStep>,
    cancel: (String) -> Unit,
) = coroutineScope {
    val declined = AtomicBoolean(false)
    pkgNames.map { pkgName ->
        async {
            if (declined.get()) return@async
            val result = reinstall(pkgName).firstOrNull { it.isCompleted() }
            if (result == InstallStep.Idle && declined.compareAndSet(false, true)) {
                pkgNames.filter { it != pkgName }.forEach(cancel)
            }
        }
    }.awaitAll()
}
// KNS <--
