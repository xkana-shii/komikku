package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.BackupReader
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import kotlinx.serialization.protobuf.ProtoBuf
import okio.BufferedSource

// KNS --> Decode one manga at a time so a large response needs no second full-size byte array.
internal fun decodeSyncBackup(source: BufferedSource, protoBuf: ProtoBuf): Backup {
    val reader = BackupReader(source, protoBuf)
    val manga = ArrayList<BackupManga>()
    while (reader.nextEntry()) {
        manga += reader.readEntry()
    }
    return reader.readMetadata().copy(backupManga = manga)
}
// KNS <--
