package eu.kanade.tachiyomi.data.updater

// KNS --> Shared fallback when a GitHub asset has no published digest.
internal fun matchesUpdateVersion(apkVersion: String?, targetVersion: String): Boolean {
    if (apkVersion == null) return false
    val cleanTarget = targetVersion.removePrefix("r").removePrefix("v")
    return apkVersion == cleanTarget ||
        apkVersion.substringAfterLast('-') == cleanTarget ||
        apkVersion.endsWith("-$cleanTarget")
}

internal fun previewPackageName(currentPackageName: String): String =
    currentPackageName.removeSuffix(".dev").removeSuffix(".beta") + ".beta"
// KNS <--
