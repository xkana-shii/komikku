package eu.kanade.tachiyomi.data.backup.models

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import mihon.core.common.MangaOrdinal
import mihon.core.common.extensions.JsonObjectEmptyBytes
import mihon.core.common.extensions.toByteArray
import mihon.core.common.extensions.toEpochMillisOrZero
import mihon.core.common.extensions.toInstantOrNull
import mihon.core.common.extensions.toJsonObject
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterStats
import tachiyomi.domain.chapter.model.ChapterThumbnail
import tachiyomi.domain.chapter.model.ContentAccess
import tachiyomi.domain.chapter.service.ChapterRecognition
import kotlin.time.Instant

@Serializable
class BackupChapter(
    // in 1.x some of these values have different names
    // url is called key in 1.x
    // SY -->
    @EncodeDefault
    @ProtoNumber(1) var url: String = "",
    @EncodeDefault
    @ProtoNumber(2) var name: String = "",
    // SY <--
    @ProtoNumber(3) var scanlator: String? = null,
    @ProtoNumber(4) var read: Boolean = false,
    @ProtoNumber(5) var bookmark: Boolean = false,
    // lastPageRead is called progress in 1.x
    @ProtoNumber(6) var lastPageRead: Long = 0,
    @ProtoNumber(7) var dateFetch: Long = 0,
    @ProtoNumber(8) var dateUpload: Long = 0,
    // chapterNumber is called number is 1.x
    @ProtoNumber(9) var chapterNumber: Float = 0F,
    @ProtoNumber(10) var sourceOrder: Long = 0,
    @ProtoNumber(11) var lastModifiedAt: Long = 0,
    @ProtoNumber(12) var version: Long = 0,
    @ProtoNumber(13) var memo: ByteArray = JsonObjectEmptyBytes,
    // KNS -->
    // 14/15 keep the previous personal fork's numbers. The color is written for every bookmarked
    // chapter (0 = ordinary included), so a missing value means "unknown", never "ordinary".
    @ProtoNumber(14) var bookmarkColor: Int? = null,
    /** Legacy Fillermark of old-fork backups; only read, converted into a blacklist entry. */
    @ProtoNumber(15) var fillermark: Boolean = false,
    // KNS <--
    // KNS --> Komi-kun numbers these 14-25; 14 and 15 are this fork's shipped fields, so they move to the reserved block
    @ProtoNumber(10100) var volume: String? = null,
    @ProtoNumber(10101) var number: String? = null,
    @ProtoNumber(10102) var scanlators: List<String> = emptyList(),
    @ProtoNumber(10103) var language: String? = null,
    @ProtoNumber(10104) var contentAccess: Int = 0,
    @ProtoNumber(10105) var note: String? = null,
    @ProtoNumber(10106) var unlockAt: Long? = null,
    @ProtoNumber(10107) var thumbnailUrl: String? = null,
    @ProtoNumber(10108) var thumbnailAspectRatio: Double = 1.0,
    @ProtoNumber(10109) var views: Long? = null,
    @ProtoNumber(10110) var likes: Long? = null,
    @ProtoNumber(10111) var hasMusic: Boolean = false,
    // KNS <--
) {
    fun toChapterImpl(): Chapter {
        return Chapter.create().copy(
            url = this@BackupChapter.url,
            name = this@BackupChapter.name,
            volume = this@BackupChapter.volume?.let(MangaOrdinal::parse)?.takeIf { it.isKnown },
            number = this@BackupChapter.number?.let(MangaOrdinal::parse)?.takeIf { it.isKnown }
                ?: ChapterRecognition.fromDouble(this@BackupChapter.chapterNumber.toDouble()),
            scanlators = this@BackupChapter.scanlators.ifEmpty { listOfNotNull(this@BackupChapter.scanlator) }
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct(),
            language = this@BackupChapter.language,
            contentAccess = ContentAccess.of(
                this@BackupChapter.contentAccess,
                this@BackupChapter.unlockAt?.let(Instant::fromEpochMilliseconds),
            ),
            note = this@BackupChapter.note,
            thumbnail = ChapterThumbnail.of(this@BackupChapter.thumbnailUrl, this@BackupChapter.thumbnailAspectRatio),
            stats = ChapterStats(
                views = this@BackupChapter.views?.takeIf { it >= 0 },
                likes = this@BackupChapter.likes?.takeIf { it >= 0 },
            ),
            hasMusic = this@BackupChapter.hasMusic,
            read = this@BackupChapter.read,
            bookmark = this@BackupChapter.bookmark,
            // Only untrusted source of this value, and a truncating narrow can land negative
            lastPageRead = this@BackupChapter.lastPageRead.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
            dateFetch = Instant.fromEpochMilliseconds(this@BackupChapter.dateFetch),
            dateUpload = this@BackupChapter.dateUpload.toInstantOrNull(),
            sourceOrder = this@BackupChapter.sourceOrder,
            lastModifiedAt = this@BackupChapter.lastModifiedAt,
            version = this@BackupChapter.version,
            memo = this@BackupChapter.memo.toJsonObject(),
            // KNS -->
            bookmarkColor = this@BackupChapter.bookmarkColor ?: Chapter.BOOKMARK_COLOR_UNKNOWN,
            // KNS <--
        )
    }
}

fun Chapter.toBackupChapter() = BackupChapter(
    url = url,
    name = name,
    chapterNumber = number?.value?.toFloat() ?: -2f,
    scanlator = scanlator,
    volume = volume?.toString(),
    number = number?.toString(),
    scanlators = scanlators,
    language = language,
    contentAccess = contentAccess.code,
    unlockAt = contentAccess.unlockAt?.toEpochMilliseconds(),
    note = note,
    thumbnailUrl = thumbnail?.url,
    thumbnailAspectRatio = thumbnail?.aspectRatio ?: 1.0,
    views = stats.views,
    likes = stats.likes,
    hasMusic = hasMusic,
    read = read,
    bookmark = bookmark,
    lastPageRead = lastPageRead.toLong(),
    dateFetch = dateFetch.toEpochMilliseconds(),
    dateUpload = dateUpload.toEpochMillisOrZero(),
    sourceOrder = sourceOrder,
    lastModifiedAt = lastModifiedAt,
    version = version,
    memo = memo.toByteArray(),
    // KNS -->
    bookmarkColor = bookmarkColor.takeIf { bookmark },
    // KNS <--
)
