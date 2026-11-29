package eu.kanade.tachiyomi.data.updater

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import eu.kanade.tachiyomi.util.lang.Hash
import java.io.File

// KNS --> A notification can outlive its worker, so validate the APK again when Install is tapped.
internal fun isValidUpdateApk(
    context: Context,
    file: File,
    expectedPackageName: String,
    releaseVersion: String?,
    digest: String?,
): Boolean {
    if (!file.isFile || file.length() == 0L) return false
    val expectedSha256 = Hash.extractSha256(digest)
    if (!digest.isNullOrBlank() && expectedSha256 == null) return false

    val archiveInfo = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageArchiveInfo(file.absolutePath, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
        }
    } catch (_: Exception) {
        null
    }
    if (archiveInfo?.packageName != expectedPackageName) return false

    if (expectedSha256 != null) {
        return runCatching { Hash.sha256(file).equals(expectedSha256, ignoreCase = true) }.getOrDefault(false)
    }
    return releaseVersion == null || matchesUpdateVersion(archiveInfo.versionName, releaseVersion)
}
// KNS <--
