package eu.kanade.tachiyomi.data.track.mangabaka

import dev.icerock.moko.resources.StringResource
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.track.model.SeriesEnd
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.data.track.BaseTracker
import eu.kanade.tachiyomi.data.track.DeletableTracker
import eu.kanade.tachiyomi.data.track.TrackerDependencies
import eu.kanade.tachiyomi.data.track.mangabaka.dto.MangaBakaOAuth
import eu.kanade.tachiyomi.data.track.model.TrackMangaMetadata
import eu.kanade.tachiyomi.data.track.model.TrackSearch
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import tachiyomi.domain.manga.model.SequelPrequelEntry
import tachiyomi.i18n.MR
import tachiyomi.domain.track.model.Track as DomainTrack

@Inject
@SingleIn(AppScope::class)
class MangaBaka(
    dependencies: TrackerDependencies,
    private val json: Json,
) : BaseTracker(11L, "MangaBaka", dependencies),
    DeletableTracker {

    private val interceptor by lazy { MangaBakaInterceptor(this, json) }
    private val api by lazy { MangaBakaApi(id, client, interceptor, json) }

    // KNS -->
    override suspend fun getRelatedEntries(remoteId: Long): List<SequelPrequelEntry> {
        val series = api.getSeries(remoteId) ?: return emptyList()
        return series.relationships.orEmpty()
            .distinctBy { it.seriesId }
            .take(MAX_RELATIONS)
            .mapNotNull { relation ->
                api.getSeries(relation.seriesId)?.toRelatedEntry(relation.relationType, id)
            }
    }
    // KNS <--

    override val supportsReadingDates: Boolean = true
    override val supportsVolumes: Boolean = true
    override val supportsFractionalVolumes: Boolean = true
    override val supportsFractionalChapters: Boolean = true
    override val supportsPrivateTracking: Boolean = true

    private val defaultStatusPreference = trackPreferences.mangabakaDefaultStatus
    private val scorePreference = trackPreferences.mangabakaScoreType

    override fun getLogo(): Int = R.drawable.brand_mangabaka

    override fun mangaUrl(remoteId: String): String = "https://mangabaka.org/$remoteId"

    override fun getStatusList(): List<Long> {
        return listOf(READING, COMPLETED, PAUSED, DROPPED, PLAN_TO_READ, REREADING, CONSIDERING)
    }

    override fun getStatus(status: Long): StringResource? = when (status) {
        CONSIDERING -> MR.strings.considering
        COMPLETED -> MR.strings.completed
        DROPPED -> MR.strings.dropped
        PAUSED -> MR.strings.paused
        PLAN_TO_READ -> MR.strings.plan_to_read
        READING -> MR.strings.reading
        REREADING -> MR.strings.repeating
        else -> null
    }

    override fun getReadingStatus(): Long = READING

    override fun getRereadingStatus(): Long = REREADING

    override fun getCompletionStatus(): Long = COMPLETED

    // KUN -->
    override fun hasNotStartedReading(status: Long): Boolean = status == PLAN_TO_READ
    // KUN <--

    override fun getScoreList(): List<String> = getScoreRange().map(Int::toString)

    // score preference only dictates step size, scores are always 0-100
    override fun get10PointScore(track: DomainTrack): Double = track.score / 10.0

    override fun indexToScore(index: Int): Double = getScoreRange().toList()[index].toDouble()

    override fun displayScore(track: DomainTrack): String = track.score.toInt().toString()

    // KNS -->
    /**
     * Whether the progress reaches the end of the series. Reaching MangaBaka's count only ends a series that
     * MangaBaka lists as completed: a releasing, hiatus or upcoming one just has that many chapters so far,
     * so reading all of them (or more than the count it last had) stays Reading. The series is fetched for this,
     * which also refreshes the stored count; a failed request counts as not finished.
     */
    override suspend fun checkSeriesEnd(track: DomainTrack, reachesTotal: Boolean): SeriesEnd {
        val readsAllChapters = track.totalChapters > 0 && track.lastReadChapter >= track.totalChapters
        val notReached = SeriesEnd(false, track.totalChapters)
        if (!reachesTotal && !readsAllChapters) return notReached
        val series = try {
            api.getSeries(track.remoteId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return notReached
        val totalChapters = series.chapterCount() ?: track.totalChapters
        val isReached = if (readsAllChapters) {
            MangaBakaCompletion.isFinished(series.isFinished(), track.lastReadChapter, totalChapters)
        } else {
            // Entries read by volume only
            series.isFinished()
        }
        return SeriesEnd(isReached, totalChapters)
    }
    // KNS <--

    override suspend fun update(track: Track): Track {
        return api.updateLibManga(track)
    }

    override suspend fun bind(
        track: Track,
        hasReadChapters: Boolean,
    ): Track {
        val remoteTrack = api.findLibManga(track)
        return if (remoteTrack != null) {
            track.copyPersonalFrom(remoteTrack, copyRemotePrivate = false)
            track.title = remoteTrack.title
            track.remote_id = remoteTrack.remote_id
            // KNS -->
            if (remoteTrack.total_volumes > 0) track.total_volumes = remoteTrack.total_volumes
            if (remoteTrack.total_chapters > 0) track.total_chapters = remoteTrack.total_chapters
            // KNS <--

            if (track.status != COMPLETED) {
                val isRereading = track.status == REREADING
                track.status = if (!isRereading && hasReadChapters) READING else track.status
            }

            update(track)
        } else {
            // Set default fields if it's not found in the list
            track.status = if (hasReadChapters) READING else getDefaultStatus()
            track.score = 0.0

            api.addLibManga(track)
        }
    }

    override suspend fun search(query: String): List<TrackSearch> {
        if (query.startsWith(SEARCH_ID_PREFIX)) {
            query.substringAfter(SEARCH_ID_PREFIX).trim().toIntOrNull()?.let { id ->
                return api.getMangaDetails(id)?.let { listOf(it) } ?: emptyList()
            }
        }

        return api.search(query)
    }

    override suspend fun refresh(track: Track): Track {
        val remoteTrack = api.findLibManga(track) ?: throw Exception("Could not find manga")
        track.copyPersonalFrom(remoteTrack)
        track.remote_id = remoteTrack.remote_id
        track.title = remoteTrack.title
        // KNS --> keep the counts current: they are what the progress display and completion check use
        if (remoteTrack.total_volumes > 0) track.total_volumes = remoteTrack.total_volumes
        if (remoteTrack.total_chapters > 0) track.total_chapters = remoteTrack.total_chapters
        // KNS <--
        return track
    }

    override suspend fun login(username: String, password: String) = login(password)

    suspend fun login(code: String) {
        try {
            val oauth = api.getAccessToken(code)
            interceptor.setAuth(oauth)
            val currentUser = api.getCurrentUser()
            val scoreType = when (currentUser.ratingSteps) {
                1 -> STEP_1
                5 -> STEP_5
                10 -> STEP_10
                20 -> STEP_20
                25 -> STEP_25
                else -> throw Exception("Unknown score step size ${currentUser.ratingSteps}")
            }
            scorePreference.set(scoreType)
            saveDisplayUsername(currentUser.nickname ?: currentUser.preferredUsername ?: currentUser.id)
            storeDefaultStatus(currentUser.libraryDefaultStatus)
            saveCredentials("user", oauth.accessToken)
        } catch (_: Exception) {
            logout()
        }
    }

    override suspend fun updateUserConfig() {
        val currentUser = api.getCurrentUser()
        val scoreType = when (currentUser.ratingSteps) {
            1 -> STEP_1
            5 -> STEP_5
            10 -> STEP_10
            20 -> STEP_20
            25 -> STEP_25
            else -> throw Exception("Unknown score step size ${currentUser.ratingSteps}")
        }
        scorePreference.set(scoreType)
        saveDisplayUsername(currentUser.nickname ?: currentUser.preferredUsername ?: currentUser.id)
        storeDefaultStatus(currentUser.libraryDefaultStatus)
    }

    fun saveToken(oauth: MangaBakaOAuth?) {
        trackPreferences.trackToken(this).set(json.encodeToString(oauth))
    }

    fun restoreToken(): MangaBakaOAuth? {
        return try {
            json.decodeFromString(trackPreferences.trackToken(this).get())
        } catch (_: Exception) {
            null
        }
    }

    fun verifyOAuthState(state: String): Boolean = api.verifyOAuthState(state)

    override fun logout() {
        super.logout()
        trackPreferences.trackToken(this).delete()
        interceptor.setAuth(null)
    }

    // KNS -->
    override val supportsMangaMetadata = true

    override suspend fun getMangaMetadata(track: DomainTrack): TrackMangaMetadata = api.getMangaMetadata(track)
    // KNS <--

    override suspend fun delete(track: DomainTrack) {
        api.deleteLibManga(track)
    }

    private fun getDefaultStatus(): Long = when (defaultStatusPreference.get()) {
        PREF_CONSIDERING -> CONSIDERING
        PREF_PTR -> PLAN_TO_READ
        else -> PLAN_TO_READ
    }

    private fun storeDefaultStatus(defaultStatus: String?) = when (defaultStatus?.lowercase()) {
        PREF_PTR -> defaultStatusPreference.set(PREF_PTR)
        PREF_CONSIDERING -> defaultStatusPreference.set(PREF_CONSIDERING)
        else -> defaultStatusPreference.set(PREF_PTR)
    }

    private fun getScoreRange(): IntProgression = when (scorePreference.get()) {
        STEP_1 -> STEP_1_SCORES
        STEP_5 -> STEP_5_SCORES
        STEP_10 -> STEP_10_SCORES
        STEP_20 -> STEP_20_SCORES
        STEP_25 -> STEP_25_SCORES
        else -> throw Exception("Unknown score type")
    }

    companion object {
        const val READING = 1L
        const val COMPLETED = 2L
        const val PAUSED = 3L
        const val DROPPED = 4L
        const val PLAN_TO_READ = 5L
        const val REREADING = 6L
        const val CONSIDERING = 7L

        const val PREF_CONSIDERING = "considering"
        const val PREF_PTR = "plan_to_read"

        const val STEP_1 = "STEP_1"
        const val STEP_5 = "STEP_5"
        const val STEP_10 = "STEP_10"
        const val STEP_20 = "STEP_20"
        const val STEP_25 = "STEP_25"

        // 1, 2, ..., 99, 100
        private val STEP_1_SCORES = IntRange(0, 100)

        // 5, 10, ..., 95, 100
        private val STEP_5_SCORES = IntRange(0, 100).step(5)

        // 10, 20, ..., 90, 100
        private val STEP_10_SCORES = IntRange(0, 100).step(10)

        // 20, 40, ..., 80, 100
        private val STEP_20_SCORES = IntRange(0, 100).step(20)

        // 25, 50, 75, 100
        private val STEP_25_SCORES = IntRange(0, 100).step(25)

        private const val SEARCH_ID_PREFIX = "id:"
    }
}
