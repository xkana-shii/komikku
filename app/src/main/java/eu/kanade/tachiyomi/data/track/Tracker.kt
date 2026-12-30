package eu.kanade.tachiyomi.data.track

import androidx.annotation.CallSuper
import androidx.annotation.DrawableRes
import dev.icerock.moko.resources.StringResource
import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.data.track.model.TrackMangaMetadata
import eu.kanade.tachiyomi.data.track.model.TrackSearch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.OkHttpClient
import tachiyomi.domain.manga.model.SequelPrequelEntry
import tachiyomi.domain.track.model.TrackDate
import kotlin.time.Instant
import tachiyomi.domain.track.model.Track as DomainTrack

interface Tracker {

    val id: Long

    val name: String

    val client: OkHttpClient

    // Application and remote support for reading dates
    val supportsReadingDates: Boolean

    val keepsTimeOfReadingDates: Boolean

    fun toTrackDate(instant: Instant): TrackDate

    val supportsPrivateTracking: Boolean

    @DrawableRes
    fun getLogo(): Int

    fun getStatusList(): List<Long>

    fun getStatus(status: Long): StringResource?

    fun getReadingStatus(): Long

    fun getRereadingStatus(): Long

    fun getCompletionStatus(): Long

    fun getScoreList(): List<String>

    // TODO: Store all scores as 10 point in the future maybe?
    fun get10PointScore(track: DomainTrack): Double

    fun indexToScore(index: Int): Double

    fun displayScore(track: DomainTrack): String

    suspend fun update(track: Track, didReadChapter: Boolean = false): Track

    suspend fun bind(track: Track, hasReadChapters: Boolean = false): Track

    suspend fun search(query: String): List<TrackSearch>

    suspend fun refresh(track: Track): Track

    suspend fun login(username: String, password: String)

    @CallSuper
    fun logout()

    suspend fun refreshUser()

    val isLoggedIn: Boolean

    val isLoggedInFlow: Flow<Boolean>

    val isRefreshingFlow: StateFlow<Boolean>

    val refreshResultFlow: SharedFlow<RefreshResult>

    fun getUsername(): String

    fun getPassword(): String

    fun getDisplayUsername(): String

    fun saveDisplayUsername(displayName: String)

    fun saveCredentials(username: String, password: String)

    // TODO: move this to an interactor, and update all trackers based on common data
    suspend fun register(item: Track, mangaId: Long)

    suspend fun setRemoteStatus(track: Track, status: Long)

    suspend fun setRemoteLastChapterRead(track: Track, chapterNumber: Int): /* KMK --> */ Track /* KMK <-- */

    suspend fun setRemoteScore(track: Track, scoreString: String)

    suspend fun setRemoteStartDate(track: Track, date: TrackDate?)

    suspend fun setRemoteFinishDate(track: Track, date: TrackDate?)

    suspend fun setRemotePrivate(track: Track, private: Boolean)

    // KNS -->
    /** Whether [getMangaMetadata] is implemented, which the metadata editor's autofill requires. */
    val supportsMangaMetadata: Boolean
        get() = false
    // KNS <--

    // SY -->
    suspend fun getMangaMetadata(track: DomainTrack): TrackMangaMetadata

    suspend fun searchById(id: String): TrackSearch?

    // KNS -->
    /** Titles the service relates to the entry [remoteId] (sequels, prequels, ...); none by default. */
    suspend fun getRelatedEntries(remoteId: Long): List<SequelPrequelEntry> = emptyList()
    // KNS <--
    // SY <--

    // KMK -->
    fun hasNotStartedReading(status: Long): Boolean
    // KMK <--
}
