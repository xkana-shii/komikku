package komikun.sync

import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import eu.kanade.tachiyomi.data.sync.normalizeHitomiIdentity
import eu.kanade.tachiyomi.data.sync.normalizedMangaKey
import komikun.backup.copyForMutation
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.protobuf.ProtoBuf
import java.io.File

/**
 * The manga-payload sections of one remote entry a force push must carry over because the user
 * disabled that section locally: a forced payload replaces every manga field, so without these
 * values the upload would blank the server's copy. Only disabled sections are stored; each field
 * is null when the matching section syncs normally, and [CustomInfo] is null when custom info
 * syncs. The lists alias the remote snapshot's lists; nothing here copies them.
 *
 * This is the streaming-shaped counterpart of the disabled-section copy in
 * `preserveForcePushSections` (SyncDelta.kt): one entry's worth of values at a time, never the
 * whole library.
 */
internal data class PreservedForcePushSections(
    val history: List<BackupHistory>? = null,
    val tracking: List<BackupTracking>? = null,
    val categories: List<Long>? = null,
    val customInfo: CustomInfo? = null,
) {

    /**
     * The custom-info overrides and the "included" marker of one remote entry. The marker travels
     * with the values: the restore half must see the same "included" state the server holds, not
     * this device's disabled-section default.
     */
    internal data class CustomInfo(
        val customTitle: String?,
        val customArtist: String?,
        val customAuthor: String?,
        val customThumbnailUrl: String?,
        val customDescription: String?,
        val customGenre: List<String>?,
        val customStatus: Int,
        val customInfoIncluded: Boolean?,
    )
}

/**
 * Collects the disabled-section values of the remote force-push snapshot, keyed by normalized
 * Hitomi identity — the same key [preserveForcePushSections] matches on.
 *
 * [remote] must already represent the coalesced snapshot (the caller coalesces duplicate Hitomi
 * groups first). Entries stream one at a time, a later duplicate of an identity replaces the
 * earlier one exactly like [associateBy], and full [BackupManga] entries are never retained: only
 * the disabled-section fields of each entry.
 */
internal fun collectForcePushSections(
    remote: StagedBackup,
    settings: SyncSettings,
): Map<Pair<Long, String>, PreservedForcePushSections> {
    val collect = !settings.history ||
        !settings.tracking ||
        !settings.categories ||
        !settings.customInfo
    if (!collect) return emptyMap()
    val sections = HashMap<Pair<Long, String>, PreservedForcePushSections>()
    remote.readEntries { entry ->
        val key = normalizedMangaKey(entry.source, entry.url)
        sections[key] = PreservedForcePushSections(
            history = if (!settings.history) entry.history else null,
            tracking = if (!settings.tracking) entry.tracking else null,
            categories = if (!settings.categories) entry.categories else null,
            customInfo = if (!settings.customInfo) {
                PreservedForcePushSections.CustomInfo(
                    customTitle = entry.customTitle,
                    customArtist = entry.customArtist,
                    customAuthor = entry.customAuthor,
                    customThumbnailUrl = entry.customThumbnailUrl,
                    customDescription = entry.customDescription,
                    customGenre = entry.customGenre,
                    customStatus = entry.customStatus,
                    customInfoIncluded = entry.customInfoIncluded,
                )
            } else {
                null
            },
        )
    }
    return sections
}

/**
 * Stages the force-push upload of [local] without ever materializing its library: entries stream
 * from the local staged file one at a time into a fresh staged file at [destination], normalized,
 * patched with the remote's disabled-section values and raised to the forced versions — the exact
 * order of operations `preserveForcePushSections` and `applyForcePushVersions` (SyncDelta.kt) use
 * (normalize, preserve, then raise versions). [local]'s file is only read, never written.
 *
 * The decoded entries are owned by this layer and mutated in place; [metadata] passes through
 * unchanged and must not carry manga entries.
 */
internal suspend fun transformForcePushUpload(
    local: StagedBackup,
    destination: File,
    protoBuf: ProtoBuf,
    preserved: Map<Pair<Long, String>, PreservedForcePushSections>,
    settings: SyncSettings,
    forceVersion: Long,
    forceModifiedAt: Long,
    forceFavoriteAt: Long,
    metadata: Backup,
    limits: BackupLimits = BackupLimits(),
): StagedBackup = StagedBackup.stageLocal(
    destination = destination,
    protoBuf = protoBuf,
    entries = flow {
        local.entries().collect { decoded ->
            // One shallow copy per entry, like the list path's copyForMutation: it also breaks
            // `memo`'s identity against its default instance, so the upload encodes byte for
            // byte like the in-memory path instead of omitting the default-valued field.
            val entry = decoded.copyForMutation()
            // Normalize the identity in place so a canonical local entry and a legacy remote
            // entry converge on the same key, then restore the disabled sections from the
            // server's copy before the forced versions replace every field.
            entry.normalizeHitomiIdentity()
            val remote = preserved[normalizedMangaKey(entry.source, entry.url)]
            if (remote != null) {
                remote.history?.let { entry.history = it }
                remote.tracking?.let { entry.tracking = it }
                remote.categories?.let { entry.categories = it }
                remote.customInfo?.let { custom ->
                    entry.customTitle = custom.customTitle
                    entry.customArtist = custom.customArtist
                    entry.customAuthor = custom.customAuthor
                    entry.customThumbnailUrl = custom.customThumbnailUrl
                    entry.customDescription = custom.customDescription
                    entry.customGenre = custom.customGenre
                    entry.customStatus = custom.customStatus
                    entry.customInfoIncluded = custom.customInfoIncluded
                }
            }
            entry.version = maxOf(entry.version, forceVersion)
            entry.lastModifiedAt = maxOf(entry.lastModifiedAt, forceModifiedAt)
            entry.favoriteModifiedAt = maxOf(entry.favoriteModifiedAt ?: 0L, forceFavoriteAt)
            // The list path raises the versions on per-chapter copies, so the streaming path
            // copies them the same way: the encoded upload stays byte for byte identical.
            entry.chapters = entry.chapters.map { decodedChapter ->
                val chapter = decodedChapter.copyForMutation()
                chapter.version = maxOf(chapter.version, forceVersion)
                chapter.lastModifiedAt = maxOf(chapter.lastModifiedAt, forceModifiedAt)
                chapter
            }
            emit(entry)
        }
    },
    since = null,
    coalesceHitomi = false,
    completeChapterList = false,
    limits = limits,
    metadataFor = { _, _ -> metadata },
)

/**
 * Raises [BackupCategory] versions to the forced sync versions, mirroring the category half of
 * [applyForcePushVersions] without mutating the input: when [bumpCategories] is false the list
 * comes back unchanged (the upload carries the server's copy, and bumping it would make that copy
 * win over the server's own version); otherwise every category gets a copy with the max version
 * and last-modified time.
 */
internal fun applyForcePushVersionsToCategories(
    categories: List<BackupCategory>,
    forceVersion: Long,
    forceModifiedAt: Long,
    bumpCategories: Boolean,
): List<BackupCategory> = if (!bumpCategories) {
    categories
} else {
    categories.map { original ->
        val category = original.copyForMutation()
        category.version = maxOf(category.version, forceVersion)
        category.lastModifiedAt = maxOf(category.lastModifiedAt, forceModifiedAt)
        category
    }
}
