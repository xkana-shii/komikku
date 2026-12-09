package eu.kanade.tachiyomi.data.backup.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber

/**
 * SY-specific file
 *
 * The payload of the `sy.source_category_order` sync item: the uids of the source categories in
 * display order. It travels inside a [BackupSyncItem], never as a `Backup` field, so its number is
 * the message's own and not drawn from the fork's `10000-10999` block.
 */
@Serializable
class BackupSourceCategoryOrder(
    @ProtoNumber(1) val uids: List<Long> = emptyList(),
)
