// KNS -->
package eu.kanade.tachiyomi.data.sync.drive

import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.backup.create.isAppPreferenceInEnabledSection
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupDeletedItem
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupFeed
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.data.backup.models.BackupSourceCategory
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import eu.kanade.tachiyomi.data.sync.ITEM_KIND_SOURCE_CATEGORY
import eu.kanade.tachiyomi.data.sync.ItemId
import eu.kanade.tachiyomi.data.sync.SettingsItems
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.data.sync.TOMBSTONE_CATEGORY
import eu.kanade.tachiyomi.data.sync.TOMBSTONE_CHAPTER
import eu.kanade.tachiyomi.data.sync.TOMBSTONE_HISTORY
import eu.kanade.tachiyomi.data.sync.TOMBSTONE_MANGA
import eu.kanade.tachiyomi.data.sync.TOMBSTONE_SAVED_SEARCH
import eu.kanade.tachiyomi.data.sync.fingerprints
import eu.kanade.tachiyomi.data.sync.mangaFieldNumbers
import eu.kanade.tachiyomi.data.sync.mangaFieldsLeftOut
import eu.kanade.tachiyomi.data.sync.mangaFieldsNeverUploaded
import eu.kanade.tachiyomi.data.sync.mangaTombstoneKey
import eu.kanade.tachiyomi.data.sync.siblingNameKey
import eu.kanade.tachiyomi.data.sync.sourceCategoryItemKey
import eu.kanade.tachiyomi.data.sync.withoutDeviceSpecific
import komikun.sync.StagedBackup
import kotlinx.serialization.KSerializer
import kotlinx.serialization.protobuf.ProtoBuf
import tachiyomi.domain.category.model.Category
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream

private const val FIELD_MANGA = 1
private const val FIELD_CATEGORIES = 2
private const val FIELD_SOURCES = 101
private const val FIELD_PREFERENCES = 104
private const val FIELD_SOURCE_PREFERENCES = 105
private const val FIELD_EXTENSION_STORES = 106
private const val FIELD_SAVED_SEARCHES = 600
private const val FIELD_SOURCE_CATEGORIES = 602
private const val FIELD_FEEDS = 610
private const val FIELD_DELETIONS = 11000

private const val MANGA_CHAPTERS = 16
private const val MANGA_CATEGORIES = 17
private const val MANGA_TRACKING = 18
private const val MANGA_FAVORITE = 100
private const val MANGA_HISTORY = 104
private const val MANGA_MODIFIED_AT = 106
private const val MANGA_VERSION = 109
private const val MANGA_CUSTOM_INFO_INCLUDED = 10000

private const val CHAPTER_MODIFIED_AT = 11
private const val CHAPTER_VERSION = 12

private const val KEY_SEPARATOR = '\u001f'

/** Seconds since 1970 stay below this for thousands of years, milliseconds have been above it since 1973. */
private const val FIRST_MILLISECOND_TIME = 100_000_000_000L

internal fun entryKey(manga: RawMessage): String = mangaTombstoneKey(manga.long(1), manga.string(2))

/** Written only when false. */
private fun RawMessage.isFavorite(): Boolean = !hasField(MANGA_FAVORITE) || long(MANGA_FAVORITE) != 0L

internal fun feedKey(feed: BackupFeed): String {
    val search = feed.savedSearch
    return listOfNotNull(feed.source, feed.global, search?.name, search?.query, search?.filterList)
        .joinToString("$KEY_SEPARATOR")
}

internal class DriveMergeInput(
    /** What this device holds: its library and all of its settings, not only the changed ones. */
    val local: StagedBackup,
    val drive: StagedBackup,
    val options: SyncSettings,
    /** The settings changed here since the last sync. Any other setting that differs takes Drive's value. */
    val changedSettings: Set<ItemId>,
    /** The settings as this device last synced them. */
    val syncedSettings: Map<ItemId, String>,
    /** What was deleted here since the last sync. */
    val pending: List<BackupDeletedItem>,
    /** The upload this device last applied; a deletion made later is news to it. */
    val lastSeq: Long,
    /** The number of the upload this merge makes. */
    val seq: Long,
    /** Google's clock, in seconds. */
    val now: Long,
    /** Also sends back copies that differ at the same version, for a device whose last sync may not have finished. */
    val compareAll: Boolean = false,
)

/** What a sync changed, for the log. */
internal data class DriveMergeCounts(
    val added: Int = 0,
    val updated: Int = 0,
    val removed: Int = 0,
    val received: Int = 0,
)

internal class DriveMergeResult(
    /** The file to upload. */
    val merged: StagedBackup,
    /** What this device has to apply: only the entries that differ from what it holds. */
    val answer: StagedBackup,
    /** Whether [merged] holds anything the Drive file didn't. */
    val driveChanged: Boolean,
    val sentSettings: Map<ItemId, String>,
    val counts: DriveMergeCounts,
)

/**
 * Merges this device's library into the Google Drive file with SyncYomi's rules, on the device. The file is only ever
 * worked on field by field, so whatever another version of the app wrote that this one doesn't know stays in it.
 * Neither library is held in memory.
 */
internal class DriveMerge(private val input: DriveMergeInput, private val protoBuf: ProtoBuf) {
    private val options = input.options
    private val tombstones = DriveTombstones(
        stored = input.drive.metadata.deletions,
        pending = input.pending,
        lastSeq = input.lastSeq,
        seq = input.seq,
        now = input.now,
    )
    private val leftOutFields = leftOutMangaFields(options)
    private val driveRoot = LinkedHashMap<Int, MutableList<ByteArray>>()
    private val sentSettings = HashMap<ItemId, String>()
    private var settingsChanged = false

    private var added = 0
    private var updated = 0
    private var removed = 0
    private var received = 0

    fun merge(mergedFile: File, answerFile: File): DriveMergeResult {
        val seen = HashSet<String>()
        val duplicated = HashSet<String>()
        scanBackupFile(
            file = input.drive.file,
            onEntry = { bytes, _ -> entryKey(RawMessage(bytes)).let { if (!seen.add(it)) duplicated += it } },
            onField = { number, raw -> driveRoot.getOrPut(number) { mutableListOf() } += raw },
        )

        val categories = mergeCategories()
        val sourceCategories = mergeSourceCategories()
        val metadata = ByteArrayOutputStream()
        categories.raw.forEach { metadata.writeMessage(FIELD_CATEGORIES, it) }
        sourceCategories.raw.forEach { metadata.writeMessage(FIELD_SOURCE_CATEGORIES, it) }
        val answerSettings = mergeSettings(metadata)

        val localEntries = EntryOffsets.of(input.local.file)
        val waiting = localEntries.keys.toMutableSet()
        var answerCount = 0
        mergedFile.outputStream().buffered().use { mergedOut ->
            answerFile.outputStream().buffered().use { answerOut ->
                localEntries.open().use { local ->
                    fun write(entry: MergedEntry) {
                        val bytes = entry.bytes ?: return
                        mergedOut.writeEntry(bytes)
                        if (entry.newHere) {
                            answerOut.writeEntry(bytes)
                            answerCount++
                        }
                    }

                    val context = EntryContext(
                        input.compareAll,
                        leftOutFields,
                        options,
                        tombstones,
                        categories.localOrders,
                        categories.driveOrders,
                    )
                    val groups = HashMap<String, ByteArray>()
                    if (duplicated.isNotEmpty()) {
                        scanBackupFile(input.drive.file, { bytes, _ ->
                            val key = entryKey(RawMessage(bytes))
                            if (key in duplicated) {
                                groups[key] = groups[key]?.let { first -> joinDuplicates(key, first, bytes) } ?: bytes
                            }
                        })
                    }
                    val written = HashSet<String>()
                    scanBackupFile(input.drive.file, { bytes, _ ->
                        val key = entryKey(RawMessage(bytes))
                        if (key in duplicated && !written.add(key)) return@scanBackupFile
                        waiting -= key
                        write(count(mergeEntry(key, local.read(key), groups[key] ?: bytes, context)))
                    })
                    waiting.forEach { key -> write(count(mergeEntry(key, local.read(key), null, context))) }
                }

                val deletions = tombstones.remaining()
                deletions.forEach { metadata.writeMessage(FIELD_DELETIONS, encode(BackupDeletedItem.serializer(), it)) }
                val handled = setOf(
                    FIELD_CATEGORIES,
                    FIELD_SOURCE_CATEGORIES,
                    FIELD_SOURCES,
                    FIELD_PREFERENCES,
                    FIELD_SOURCE_PREFERENCES,
                    FIELD_EXTENSION_STORES,
                    FIELD_SAVED_SEARCHES,
                    FIELD_FEEDS,
                    FIELD_DELETIONS,
                )
                driveRoot.filterKeys { it !in handled }.values.flatten().forEach { metadata.write(it, 0, it.size) }
                metadata.writeTo(mergedOut)
            }
        }

        val merged = StagedBackup.fromProtobufFile(mergedFile, protoBuf)
        val answerMetadata = Backup(
            backupCategories = if (options.categories) categories.values else emptyList(),
            backupSources = answerSettings.settings.sources,
            backupPreferences = answerSettings.settings.preferences,
            backupSourcePreferences = answerSettings.settings.sourcePreferences,
            backupExtensionStores = answerSettings.settings.extensionStores,
            backupSavedSearches = answerSettings.settings.savedSearches,
            backupSourceCategories = if (options.sourceCategories) sourceCategories.values else emptyList(),
            backupFeeds = answerSettings.feeds,
            deletions = tombstones.answer.toList(),
        )
        java.io.FileOutputStream(answerFile, true).use {
            it.write(protoBuf.encodeToByteArray(Backup.serializer(), answerMetadata))
        }
        val answer = StagedBackup.fromProtobufFile(answerFile, protoBuf)
        return DriveMergeResult(
            merged = merged,
            answer = answer,
            driveChanged = added + updated + removed > 0 || tombstones.changed || settingsChanged ||
                categories.driveChanged || sourceCategories.driveChanged || duplicated.isNotEmpty(),
            sentSettings = sentSettings,
            counts = DriveMergeCounts(added, updated, removed, received),
        )
    }

    private fun count(entry: MergedEntry): MergedEntry {
        when (entry.change) {
            EntryChange.NONE -> Unit
            EntryChange.ADDED -> added++
            EntryChange.UPDATED -> updated++
            EntryChange.REMOVED -> removed++
        }
        if (entry.newHere && entry.bytes != null) received++
        return entry
    }

    /** The same entry listed twice in the file: nothing either copy holds is dropped. */
    private fun joinDuplicates(key: String, first: ByteArray, second: ByteArray): ByteArray = mergeEntry(
        key,
        local = second,
        drive = first,
        EntryContext(
            compareAll = false,
            leftOut = emptySet(),
            options = SyncSettings(),
            tombstones = DriveTombstones(emptyList(), emptyList(), 0, 0, input.now),
            localOrders = null,
            driveOrders = null,
        ),
    ).bytes ?: first

    private class EntryContext(
        val compareAll: Boolean,
        val leftOut: Set<Int>,
        val options: SyncSettings,
        val tombstones: DriveTombstones,
        /** Where the category orders an entry was written with ended up; null keeps them as they are. */
        val localOrders: Map<Long, Long>?,
        val driveOrders: Map<Long, Long>?,
    )

    private enum class EntryChange { NONE, ADDED, UPDATED, REMOVED }

    private class MergedEntry(val bytes: ByteArray?, val newHere: Boolean, val change: EntryChange)

    private fun mergeEntry(key: String, local: ByteArray?, drive: ByteArray?, context: EntryContext): MergedEntry {
        val tombstones = context.tombstones
        var remote = drive?.let(::RawMessage)
        var mine = local?.let(::RawMessage)
        var buried = false
        if (remote != null &&
            tombstones.bury(TOMBSTONE_MANGA, key, remote.long(MANGA_VERSION), remote.long(MANGA_MODIFIED_AT))
        ) {
            remote = null
            buried = true
        }
        if (mine != null && remote == null &&
            !tombstones.admit(TOMBSTONE_MANGA, key, mine.long(MANGA_VERSION), mine.long(MANGA_MODIFIED_AT))
        ) {
            mine = null
        }
        if (mine == null && remote == null) {
            return MergedEntry(null, false, if (buried) EntryChange.REMOVED else EntryChange.NONE)
        }

        val mineVersion = mine?.long(MANGA_VERSION) ?: 0
        val mineModified = mine?.long(MANGA_MODIFIED_AT) ?: 0
        val remoteVersion = remote?.long(MANGA_VERSION) ?: 0
        val remoteModified = remote?.long(MANGA_MODIFIED_AT) ?: 0
        val mineWins = remote == null ||
            (mine != null && isNewer(mineVersion, mineModified, remoteVersion, remoteModified))
        val out = ByteArrayOutputStream()
        var newHere = false
        var newOnDrive = mineWins

        // The entry's own details, taken from the winner whole
        if (mineWins) {
            out.write(mine!!.only { it !in LIST_FIELDS && it !in context.leftOut })
            remote?.let { r ->
                out.write(r.only { it !in LIST_FIELDS && (it !in MANGA_FIELDS || it in context.leftOut) })
            }
        } else {
            out.write(remote!!.only { it !in LIST_FIELDS })
            newHere = when {
                // A device that doesn't sync its library uploads no entry at all
                mine == null -> context.options.libraryEntries && remote.isFavorite()
                isNewer(remoteVersion, remoteModified, mineVersion, mineModified) -> true
                !context.compareAll -> false
                else -> {
                    val compared = { number: Int ->
                        number in MANGA_FIELDS && number !in LIST_FIELDS && number !in context.leftOut
                    }
                    !mine.only(compared).contentEquals(remote.only(compared))
                }
            }
        }

        // Its categories, which belong to those details
        val mineOrders = mine?.longs(MANGA_CATEGORIES).orEmpty().mapOrders(context.localOrders)
        val remoteOrders = remote?.longs(MANGA_CATEGORIES).orEmpty().mapOrders(context.driveOrders)
        val orders = if (mineWins && context.options.categories) mineOrders else remoteOrders
        orders.forEach { out.writeLong(MANGA_CATEGORIES, it) }
        val categoriesDiffer = context.options.categories && mine != null && orders.toSet() != mineOrders.toSet()
        if (categoriesDiffer && context.compareAll) newHere = true

        val chapters = mergeChapters(key, mine, remote, context)
        val history = mergeHistory(key, mine, remote, context)
        val tracking = mergeTracking(key, mine, remote, mineWins, context)
        chapters.raw.forEach { out.writeMessage(MANGA_CHAPTERS, it) }
        history.raw.forEach { out.writeMessage(MANGA_HISTORY, it) }
        tracking.raw.forEach { out.writeMessage(MANGA_TRACKING, it) }
        if (mine != null) newHere = newHere || chapters.newHere || history.newHere || tracking.newHere
        newOnDrive = newOnDrive || chapters.newOnDrive || history.newOnDrive || tracking.newOnDrive

        val change = when {
            drive == null -> EntryChange.ADDED
            mineWins && remote?.isFavorite() == true && mine?.isFavorite() == false -> EntryChange.REMOVED
            newOnDrive || buried -> EntryChange.UPDATED
            else -> EntryChange.NONE
        }
        return MergedEntry(out.toByteArray(), newHere, change)
    }

    private class MergedList(val raw: Collection<ByteArray>, val newHere: Boolean, val newOnDrive: Boolean)

    private fun mergeChapters(key: String, mine: RawMessage?, remote: RawMessage?, context: EntryContext): MergedList {
        val enabled = context.options.chapters
        val tombstones = context.tombstones
        val result = LinkedHashMap<String, ByteArray>()
        val versions = HashMap<String, Pair<Long, Long>>()
        var newOnDrive = false
        var newHere = false
        remote?.messages(MANGA_CHAPTERS).orEmpty().forEach { raw ->
            val chapter = RawMessage(raw)
            val url = chapter.string(1)
            val version = chapter.long(CHAPTER_VERSION)
            val modifiedAt = chapter.long(CHAPTER_MODIFIED_AT)
            if (enabled && tombstones.bury(TOMBSTONE_CHAPTER, "$key$KEY_SEPARATOR$url", version, modifiedAt)) {
                newOnDrive = true
                return@forEach
            }
            val listed = versions[url]
            if (listed != null && !isNewer(version, modifiedAt, listed.first, listed.second)) return@forEach
            result[url] = raw
            versions[url] = version to modifiedAt
        }
        if (enabled) {
            val driveOnly = result.keys.toMutableSet()
            mine?.messages(MANGA_CHAPTERS).orEmpty().forEach { raw ->
                val chapter = RawMessage(raw)
                val url = chapter.string(1)
                val version = chapter.long(CHAPTER_VERSION)
                val modifiedAt = chapter.long(CHAPTER_MODIFIED_AT)
                val theirs = result[url]
                driveOnly -= url
                if (theirs == null) {
                    if (tombstones.admit(TOMBSTONE_CHAPTER, "$key$KEY_SEPARATOR$url", version, modifiedAt)) {
                        result[url] = raw
                        versions[url] = version to modifiedAt
                        newOnDrive = true
                    }
                    return@forEach
                }
                val (theirVersion, theirModifiedAt) = versions.getValue(url)
                if (isNewer(version, modifiedAt, theirVersion, theirModifiedAt)) {
                    result[url] = raw + unknownFields(theirs, CHAPTER_FIELDS)
                    versions[url] = version to modifiedAt
                    newOnDrive = true
                } else if (isNewer(theirVersion, theirModifiedAt, version, modifiedAt) ||
                    (context.compareAll && !raw.contentEquals(RawMessage(theirs).only { it in CHAPTER_FIELDS }))
                ) {
                    newHere = true
                }
            }
            if (driveOnly.isNotEmpty()) newHere = true
        }
        return MergedList(result.values, newHere, newOnDrive)
    }

    private fun mergeHistory(key: String, mine: RawMessage?, remote: RawMessage?, context: EntryContext): MergedList {
        val enabled = context.options.history
        val tombstones = context.tombstones
        val result = LinkedHashMap<String, ByteArray>()
        val reads = HashMap<String, Long>()
        var newOnDrive = false
        var newHere = false
        remote?.messages(MANGA_HISTORY).orEmpty().forEach { raw ->
            val history = RawMessage(raw)
            val url = history.string(1)
            val readAt = history.long(2).toMillis()
            if (readAt <= 0) return@forEach
            if (enabled &&
                tombstones.bury(TOMBSTONE_HISTORY, "$key$KEY_SEPARATOR$url", modifiedAt = readAt / 1000)
            ) {
                newOnDrive = true
                return@forEach
            }
            if (readAt <= (reads[url] ?: 0)) return@forEach
            result[url] = raw
            reads[url] = readAt
        }
        if (enabled) {
            val driveOnly = result.keys.toMutableSet()
            mine?.messages(MANGA_HISTORY).orEmpty().forEach { raw ->
                val history = RawMessage(raw)
                val url = history.string(1)
                val readAt = history.long(2).toMillis()
                driveOnly -= url
                if (readAt <= 0) return@forEach
                val theirs = result[url]
                val theirReadAt = reads[url] ?: 0
                when {
                    theirs == null -> {
                        if (tombstones.admit(TOMBSTONE_HISTORY, "$key$KEY_SEPARATOR$url", 0, readAt / 1000)) {
                            result[url] = raw
                            reads[url] = readAt
                            newOnDrive = true
                        }
                    }
                    readAt > theirReadAt -> {
                        result[url] = raw + unknownFields(theirs, HISTORY_FIELDS)
                        reads[url] = readAt
                        newOnDrive = true
                    }
                    readAt < theirReadAt -> newHere = true
                }
            }
            // Without its chapter here there is nothing to attach a read to
            if (driveOnly.isNotEmpty() && (context.options.chapters || context.compareAll)) newHere = true
        }
        return MergedList(result.values, newHere, newOnDrive)
    }

    private fun mergeTracking(
        key: String,
        mine: RawMessage?,
        remote: RawMessage?,
        mineWins: Boolean,
        context: EntryContext,
    ): MergedList {
        val enabled = context.options.tracking
        val tombstones = context.tombstones
        val linkedHere = if (enabled) {
            mine?.messages(MANGA_TRACKING).orEmpty().associateBy { RawMessage(it).long(1) }
        } else {
            emptyMap()
        }
        val result = LinkedHashMap<Long, ByteArray>()
        var newOnDrive = false
        var newHere = false
        remote?.messages(MANGA_TRACKING).orEmpty().forEach { raw ->
            val tracker = RawMessage(raw).long(1)
            if (enabled && tracker !in linkedHere && tombstones.bury(TOMBSTONE_TRACKING, "$key$KEY_SEPARATOR$tracker")) {
                newOnDrive = true
            } else {
                result[tracker] = raw
            }
        }
        if (enabled && (result.keys - linkedHere.keys).isNotEmpty()) newHere = true
        linkedHere.forEach { (tracker, raw) ->
            val theirs = result[tracker]
            if (theirs == null) {
                if (tombstones.admitUnversioned(TOMBSTONE_TRACKING, "$key$KEY_SEPARATOR$tracker")) {
                    result[tracker] = raw
                    newOnDrive = true
                }
                return@forEach
            }
            if (raw.contentEquals(RawMessage(theirs).only { it in TRACKING_FIELDS })) return@forEach
            if (mineWins) {
                result[tracker] = raw + unknownFields(theirs, TRACKING_FIELDS)
                newOnDrive = true
            } else if (context.compareAll) {
                newHere = true
            }
        }
        return MergedList(result.values, newHere, newOnDrive)
    }

    private class MergedCategories(
        val values: List<BackupCategory>,
        val raw: List<ByteArray>,
        val localOrders: Map<Long, Long>,
        val driveOrders: Map<Long, Long>,
        val driveChanged: Boolean,
    )

    private class CategoryItem(var value: BackupCategory, var unknown: ByteArray)

    private fun mergeCategories(): MergedCategories {
        var changed = false
        val items = mutableListOf<CategoryItem>()
        val driveByOrder = LinkedHashMap<Long, CategoryItem>()
        driveBodies(FIELD_CATEGORIES).forEach { body ->
            val category = protoBuf.decodeFromByteArray(BackupCategory.serializer(), body)
            if (category.uid == 0L) category.uid = Category.childUid(category.parentUid, category.name)
            if (options.categories &&
                tombstones.bury(TOMBSTONE_CATEGORY, categoryKey(category.uid), category.version, category.lastModifiedAt)
            ) {
                changed = true
                return@forEach
            }
            val item = CategoryItem(category, unknownFields(body, CATEGORY_FIELDS))
            items += item
            driveByOrder.putIfAbsent(category.order, item)
        }
        val localByOrder = LinkedHashMap<Long, CategoryItem>()
        if (options.categories) {
            // Parents first, so a child looks for its twin under the parent the merge settled on
            val uids = HashMap<Long, Long>()
            val local = input.local.metadata.backupCategories.map { protoBuf.copyOf(it) }
            local.forEach { if (it.uid == 0L) it.uid = Category.childUid(it.parentUid, it.name) }
            local.parentsFirst().forEach { category ->
                val order = category.order
                category.parentUid = uids[category.parentUid] ?: category.parentUid
                val uid = category.uid
                val twin = items.firstOrNull { it.value.uid == uid }
                    ?: items.firstOrNull { it.value.siblingNameKey() == category.siblingNameKey() }
                if (twin == null) {
                    val key = categoryKey(uid)
                    if (tombstones.admit(TOMBSTONE_CATEGORY, key, category.version, category.lastModifiedAt)) {
                        val item = CategoryItem(category, ByteArray(0))
                        items += item
                        localByOrder[order] = item
                        changed = true
                    }
                    return@forEach
                }
                localByOrder[order] = twin
                uids[uid] = twin.value.uid
                val theirs = twin.value
                if (isNewer(category.version, category.lastModifiedAt, theirs.version, theirs.lastModifiedAt)) {
                    category.uid = theirs.uid
                    twin.value = category
                    changed = true
                }
            }
        }

        // Two devices can have put different categories in the same place, and a subtree stays together
        val sorted = depthFirst(items)
        if (sorted.zipWithNext().any { (first, second) -> first.value.order >= second.value.order }) {
            sorted.forEachIndexed { index, item -> item.value.order = index.toLong() }
            changed = true
        }
        return MergedCategories(
            values = sorted.map { it.value },
            raw = sorted.map { encode(BackupCategory.serializer(), it.value) + it.unknown },
            localOrders = localByOrder.mapValues { it.value.value.order },
            driveOrders = driveByOrder.mapValues { it.value.value.order },
            driveChanged = changed,
        )
    }

    private fun depthFirst(items: List<CategoryItem>): List<CategoryItem> {
        val uids = items.mapTo(HashSet()) { it.value.uid }
        val children = items.sortedBy { it.value.order }.groupBy { item ->
            item.value.parentUid.takeIf { it in uids && it != item.value.uid } ?: 0L
        }
        val result = LinkedHashSet<CategoryItem>()
        fun visit(parent: Long) {
            children[parent].orEmpty().forEach { if (result.add(it)) visit(it.value.uid) }
        }
        visit(0L)
        // Anything left names itself as its own ancestor
        items.forEach { result.add(it) }
        return result.toList()
    }

    private class MergedSourceCategories(
        val values: List<BackupSourceCategory>,
        val raw: List<ByteArray>,
        val driveChanged: Boolean,
    )

    private fun mergeSourceCategories(): MergedSourceCategories {
        var changed = false
        val values = LinkedHashMap<Long, BackupSourceCategory>()
        val unknown = HashMap<Long, ByteArray>()
        driveBodies(FIELD_SOURCE_CATEGORIES).forEach { body ->
            val category = protoBuf.decodeFromByteArray(BackupSourceCategory.serializer(), body)
            val key = sourceCategoryItemKey(category.uid)
            if (options.sourceCategories &&
                tombstones.bury(ITEM_KIND_SOURCE_CATEGORY, key, category.version, category.lastModifiedAt)
            ) {
                changed = true
                return@forEach
            }
            values[category.uid] = category
            unknown[category.uid] = unknownFields(body, SOURCE_CATEGORY_FIELDS)
        }
        if (options.sourceCategories) {
            input.local.metadata.backupSourceCategories.forEach { category ->
                val theirs = values[category.uid]
                    ?: values.values.firstOrNull { it.name.equals(category.name, ignoreCase = true) }
                if (theirs == null) {
                    val key = sourceCategoryItemKey(category.uid)
                    if (tombstones.admit(ITEM_KIND_SOURCE_CATEGORY, key, category.version, category.lastModifiedAt)) {
                        values[category.uid] = category
                        changed = true
                    }
                    return@forEach
                }
                val newer = isNewer(category.version, category.lastModifiedAt, theirs.version, theirs.lastModifiedAt)
                if (theirs.uid != category.uid) {
                    // The same category made on both devices: it keeps the sources of both
                    val sources = (theirs.sourceIds + category.sourceIds).distinct()
                    if (newer || sources.size != theirs.sourceIds.size) {
                        values[theirs.uid] = theirs.copy(
                            sourceIds = sources,
                            version = maxOf(theirs.version, category.version) + 1,
                            lastModifiedAt = maxOf(theirs.lastModifiedAt, category.lastModifiedAt),
                        )
                        changed = true
                    }
                } else if (newer) {
                    values[theirs.uid] = category
                    changed = true
                }
            }
        }
        var sorted = values.values.sortedBy { it.order }
        if (sorted.zipWithNext().any { (first, second) -> first.order >= second.order }) {
            sorted = sorted.mapIndexed { index, category -> category.copy(order = index.toLong()) }
            changed = true
        }
        return MergedSourceCategories(
            values = sorted,
            raw = sorted.map { encode(BackupSourceCategory.serializer(), it) + (unknown[it.uid] ?: ByteArray(0)) },
            driveChanged = changed,
        )
    }

    private class AnswerSettings(val settings: SettingsItems, val feeds: List<BackupFeed>)

    private fun mergeSettings(out: ByteArrayOutputStream): AnswerSettings {
        val local = input.local.metadata
        val sources = mergeKeyed(
            drive = driveBodies(FIELD_SOURCES),
            local = local.backupSources,
            serializer = BackupSource.serializer(),
            describe = { SettingsItems(sources = listOf(it)).fingerprints(protoBuf).entries.first().toPair() },
            enabled = { true },
            yields = { it.name.isBlank() },
        )
        sources.raw.forEach { out.writeMessage(FIELD_SOURCES, it) }

        val preferences = mergeKeyed(
            drive = driveBodies(FIELD_PREFERENCES),
            local = local.backupPreferences,
            serializer = BackupPreference.serializer(),
            describe = { SettingsItems(preferences = listOf(it)).fingerprints(protoBuf).entries.first().toPair() },
            enabled = ::isSyncedPreference,
        )
        preferences.raw.forEach { out.writeMessage(FIELD_PREFERENCES, it) }

        val sourcePreferences = mergeSourcePreferences(out)

        val stores = mergeKeyed(
            drive = driveBodies(FIELD_EXTENSION_STORES),
            local = local.backupExtensionStores,
            serializer = BackupExtensionStore.serializer(),
            describe = { SettingsItems(extensionStores = listOf(it)).fingerprints(protoBuf).entries.first().toPair() },
            enabled = { options.extensionStores },
            tombstoneKind = TOMBSTONE_EXTENSION_STORE,
        )
        stores.raw.forEach { out.writeMessage(FIELD_EXTENSION_STORES, it) }

        val searches = mergeKeyed(
            drive = driveBodies(FIELD_SAVED_SEARCHES),
            local = local.backupSavedSearches,
            serializer = BackupSavedSearch.serializer(),
            describe = { SettingsItems(savedSearches = listOf(it)).fingerprints(protoBuf).entries.first().toPair() },
            enabled = { options.savedSearchesFeeds },
            tombstoneKind = TOMBSTONE_SAVED_SEARCH,
        )
        searches.raw.forEach { out.writeMessage(FIELD_SAVED_SEARCHES, it) }

        val feeds = mergeKeyed(
            drive = driveBodies(FIELD_FEEDS),
            local = local.backupFeeds,
            serializer = BackupFeed.serializer(),
            describe = { ItemId(TOMBSTONE_FEED, feedKey(it)) to "" },
            enabled = { options.savedSearchesFeeds },
            tombstoneKind = TOMBSTONE_FEED,
            recorded = false,
        )
        feeds.raw.forEach { out.writeMessage(FIELD_FEEDS, it) }

        return AnswerSettings(
            settings = SettingsItems(
                sources = sources.answer,
                preferences = preferences.answer,
                sourcePreferences = sourcePreferences,
                extensionStores = stores.answer,
                savedSearches = searches.answer,
            ),
            feeds = feeds.answer,
        )
    }

    private fun mergeSourcePreferences(out: ByteArrayOutputStream): List<BackupSourcePreferences> {
        val driveGroups = driveBodies(FIELD_SOURCE_PREFERENCES).groupBy { RawMessage(it).string(1) }
        val localGroups = input.local.metadata.backupSourcePreferences.associateBy { it.sourceKey }
        return (driveGroups.keys + localGroups.keys).mapNotNull { sourceKey ->
            val bodies = driveGroups[sourceKey].orEmpty()
            val merged = mergeKeyed(
                drive = bodies.flatMap { RawMessage(it).messages(2) },
                local = localGroups[sourceKey]?.prefs.orEmpty(),
                serializer = BackupPreference.serializer(),
                describe = { preference ->
                    val group = BackupSourcePreferences(sourceKey, listOf(preference))
                    SettingsItems(sourcePreferences = listOf(group)).fingerprints(protoBuf).entries.first().toPair()
                },
                enabled = { options.sourceSettings },
            )
            val group = ByteArrayOutputStream()
            group.writeMessage(1, sourceKey.toByteArray(Charsets.UTF_8))
            merged.raw.forEach { group.writeMessage(2, it) }
            bodies.forEach { group.write(unknownFields(it, SOURCE_PREFERENCES_FIELDS)) }
            out.writeMessage(FIELD_SOURCE_PREFERENCES, group.toByteArray())
            merged.answer.takeIf { it.isNotEmpty() }?.let { BackupSourcePreferences(sourceKey, it) }
        }
    }

    private fun isSyncedPreference(preference: BackupPreference): Boolean =
        isAppPreferenceInEnabledSection(preference.key, options.appSettings, options.sourceSettings) &&
            SyncManager.filterSyncableAppPreferences(listOf(preference), options.syncPinnedSources).isNotEmpty() &&
            SettingsItems(preferences = listOf(preference)).withoutDeviceSpecific().preferences.isNotEmpty()

    private class MergedSettings<T>(val raw: Collection<ByteArray>, val answer: List<T>)

    /** Settings carry no version: one changed here since the last sync wins, any other takes Drive's value. */
    private fun <T> mergeKeyed(
        drive: List<ByteArray>,
        local: List<T>,
        serializer: KSerializer<T>,
        describe: (T) -> Pair<ItemId, String>,
        enabled: (T) -> Boolean,
        tombstoneKind: String? = null,
        /** Whether Drive's value is only a placeholder. */
        yields: (T) -> Boolean = { false },
        recorded: Boolean = true,
    ): MergedSettings<T> {
        val known = serializer.descriptor.fieldNumbers()
        val mine = LinkedHashMap<ItemId, Pair<T, String>>()
        local.filter(enabled).forEach { value ->
            val (id, fingerprint) = describe(value)
            mine[id] = value to fingerprint
        }
        val result = LinkedHashMap<ItemId, ByteArray>()
        val answer = mutableListOf<T>()
        drive.forEach { body ->
            val value = protoBuf.decodeFromByteArray(serializer, body)
            val (id, fingerprint) = describe(value)
            if (id in result) return@forEach
            val here = mine[id]
            if (here == null && tombstoneKind != null && enabled(value) && tombstones.bury(tombstoneKind, id.key)) {
                settingsChanged = true
                return@forEach
            }
            result[id] = body
            when {
                here == null -> if (enabled(value) && !yields(value) && input.syncedSettings[id] != fingerprint) {
                    answer += value
                }
                here.second == fingerprint -> if (recorded) sentSettings[id] = fingerprint
                id in input.changedSettings || yields(value) -> {
                    result[id] = encode(serializer, here.first) + unknownFields(body, known)
                    if (recorded) sentSettings[id] = here.second
                    settingsChanged = true
                }
                else -> answer += value
            }
        }
        mine.forEach { (id, here) ->
            if (id in result) return@forEach
            if (tombstoneKind != null && !tombstones.admitUnversioned(tombstoneKind, id.key)) return@forEach
            result[id] = encode(serializer, here.first)
            if (recorded) sentSettings[id] = here.second
            settingsChanged = true
        }
        return MergedSettings(result.values, answer)
    }

    private fun driveBodies(number: Int): List<ByteArray> =
        driveRoot[number].orEmpty().flatMap { RawMessage(it).messages(number) }

    private fun <T> encode(serializer: KSerializer<T>, value: T): ByteArray = protoBuf.encodeToByteArray(serializer, value)

    /** Whether the first copy replaces the second: the higher version, or the later change at the same version. */
    private fun isNewer(version: Long, modifiedAt: Long, otherVersion: Long, otherModifiedAt: Long): Boolean =
        version > otherVersion ||
            (version == otherVersion && tombstones.clamp(modifiedAt) > tombstones.clamp(otherModifiedAt))

    private companion object {
        val LIST_FIELDS = setOf(MANGA_CHAPTERS, MANGA_CATEGORIES, MANGA_TRACKING, MANGA_HISTORY)
        val MANGA_FIELDS = BackupManga.serializer().descriptor.fieldNumbers()
        val CHAPTER_FIELDS = BackupChapter.serializer().descriptor.fieldNumbers()
        val HISTORY_FIELDS = BackupHistory.serializer().descriptor.fieldNumbers()
        val TRACKING_FIELDS = BackupTracking.serializer().descriptor.fieldNumbers()
        val CATEGORY_FIELDS = BackupCategory.serializer().descriptor.fieldNumbers()
        val SOURCE_CATEGORY_FIELDS = BackupSourceCategory.serializer().descriptor.fieldNumbers()
        val SOURCE_PREFERENCES_FIELDS = BackupSourcePreferences.serializer().descriptor.fieldNumbers()
    }
}

internal fun categoryKey(uid: Long): String = "uid:$uid"

/** The manga fields an upload says nothing about, because the user doesn't sync them or this app never writes them. */
private fun leftOutMangaFields(options: SyncSettings): Set<Int> {
    val numbers = mangaFieldNumbers()
    return buildSet {
        (mangaFieldsLeftOut(options) + mangaFieldsNeverUploaded()).forEach { add(numbers.getValue(it)) }
        if (!options.customInfo) add(MANGA_CUSTOM_INFO_INCLUDED)
    }
}

private fun List<Long>.mapOrders(orders: Map<Long, Long>?): List<Long> =
    if (orders == null) this else mapNotNull { orders[it] }.distinct()

private fun List<BackupCategory>.parentsFirst(): List<BackupCategory> {
    val byUid = associateBy { it.uid }
    fun depth(category: BackupCategory): Int {
        var depth = 0
        var parent = byUid[category.parentUid]
        while (parent != null && depth <= size) {
            depth++
            parent = byUid[parent.parentUid]
        }
        return depth
    }
    return sortedBy(::depth)
}

/** The merge renumbers categories, which must not reach the caller's own list. */
private fun ProtoBuf.copyOf(category: BackupCategory): BackupCategory =
    decodeFromByteArray(BackupCategory.serializer(), encodeToByteArray(BackupCategory.serializer(), category))

private fun Long.toMillis(): Long = if (this in 1 until FIRST_MILLISECOND_TIME) this * 1000 else this

private fun OutputStream.writeEntry(bytes: ByteArray) {
    val header = ByteArrayOutputStream()
    header.writeMessage(FIELD_MANGA, bytes)
    header.writeTo(this)
}
// KNS <--
