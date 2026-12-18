package eu.kanade.domain.track.service

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.track.model.AutoRereadResetMode
import eu.kanade.domain.track.model.AutoTrackState
import eu.kanade.tachiyomi.data.track.Tracker
import eu.kanade.tachiyomi.data.track.anilist.Anilist
import eu.kanade.tachiyomi.data.track.kitsu.Kitsu
import eu.kanade.tachiyomi.data.track.mangabaka.MangaBaka
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.preference.getEnum
import tachiyomi.domain.track.service.PreferredTrackerMap

@Inject
@SingleIn(AppScope::class)
class TrackPreferences(
    private val preferenceStore: PreferenceStore,
) {

    fun trackUsername(tracker: Tracker) = preferenceStore.getString(
        Preference.privateKey("pref_mangasync_username_${tracker.id}"),
        "",
    )

    fun trackDisplayUsername(tracker: Tracker) = preferenceStore.getString(
        Preference.privateKey("pref_mangasync_displayname_${tracker.id}"),
        "",
    )

    fun trackPassword(tracker: Tracker) = preferenceStore.getString(
        Preference.privateKey("pref_mangasync_password_${tracker.id}"),
        "",
    )

    fun trackAuthExpired(tracker: Tracker) = preferenceStore.getBoolean(
        Preference.privateKey("pref_tracker_auth_expired_${tracker.id}"),
        false,
    )

    fun setCredentials(tracker: Tracker, username: String, password: String) {
        trackUsername(tracker).set(username)
        trackPassword(tracker).set(password)
        trackAuthExpired(tracker).set(false)
    }

    fun trackToken(tracker: Tracker) = preferenceStore.getString(Preference.privateKey("track_token_${tracker.id}"), "")

    // KUN -->
    /** OAuth client ID that issued [trackToken], used to invalidate tokens after a client change. */
    fun trackOAuthClientId(tracker: Tracker) = preferenceStore.getString(
        Preference.privateKey("track_oauth_client_id_${tracker.id}"),
        "",
    )
    // KUN <--

    // KMK -->
    /**
     * PKCE code verifier of the login in progress in the browser, until its code exchange. Stored rather than
     * kept in memory, so the login still completes when the app process is killed while the browser is open.
     *
     * App state rather than private: private preferences go into backups and sync when the user includes
     * private settings, and a sync restoring another device's verifier during a login would fail it.
     */
    fun trackPkceCodeVerifier(tracker: Tracker) = preferenceStore.getString(
        Preference.appStateKey("track_pkce_code_verifier_${tracker.id}"),
        "",
    )
    // KMK <--

    val anilistScoreType = preferenceStore.getString("anilist_score_type", Anilist.POINT_10)

    val kitsuScoreType: Preference<String> = preferenceStore.getString("kitsu_score_type", Kitsu.RATING_ADVANCED)

    val mangabakaDefaultStatus: Preference<String> = preferenceStore.getString(
        "mangabaka_default_status",
        MangaBaka.PREF_PTR,
    )
    val mangabakaScoreType: Preference<String> = preferenceStore.getString("mangabaka_score_type", MangaBaka.STEP_1)

    val autoUpdateTrack = preferenceStore.getBoolean("pref_auto_update_manga_sync_key", true)

    val trackOnAddingToLibrary = preferenceStore.getBoolean("track_on_adding_to_library", true)

    val autoUpdateTrackOnMarkRead = preferenceStore.getEnum(
        "pref_auto_update_manga_on_mark_read",
        AutoTrackState.ALWAYS,
    )

    // SY -->
    val resolveUsingSourceMetadata = preferenceStore.getBoolean(
        "pref_resolve_using_source_metadata_key",
        true,
    )
    // SY <--

    // KMK -->
    val autoSyncProgressFromTrackers = preferenceStore.getBoolean("pref_auto_sync_progress_from_trackers_key", true)
    // KMK <--

    // KNS -->
    /** Preferred tracker per manga ([PreferredTrackerMap] JSON); device state, like the previous fork. */
    val preferredTrackerForManga = preferenceStore.getString(
        Preference.appStateKey("pref_preferred_tracker_for_manga"),
        "",
    )

    /** Whether completing a chapter of a manga completed on its trackers starts a reread (old fork key). */
    val autoRereadBehavior = preferenceStore.getEnum("pref_auto_reread_behavior", AutoTrackState.ASK)

    val autoRereadResetMode = preferenceStore.getEnum(
        "pref_auto_reread_reset_mode",
        AutoRereadResetMode.RESET_TO_CURRENT_CHAPTER,
    )

    /** The tracker preferred when a manga has no preference of its own; 0 = none. */
    val priorityTrackerId = preferenceStore.getLong("pref_priority_tracker_id", 0L)

    /** Applies the preferred tracker's metadata automatically (see `ApplyPriorityTrackerMetadata`). */
    val autoPriorityTrackerMetadata = preferenceStore.getBoolean("pref_auto_priority_tracker_metadata", false)

    private val preferredTrackerLock = Any()

    fun getPreferredTrackerForManga(mangaId: Long): Long? =
        PreferredTrackerMap.decode(preferredTrackerForManga.get())[mangaId]

    fun setPreferredTrackerForManga(mangaId: Long, trackerId: Long?) = synchronized(preferredTrackerLock) {
        if (mangaId > 0) {
            preferredTrackerForManga.set(PreferredTrackerMap.update(preferredTrackerForManga.get(), mangaId, trackerId))
        }
    }

    /** The manga's preferred tracker, else the global priority tracker, if it is among [applicable]. */
    fun resolvePreferredTracker(mangaId: Long, applicable: Set<Long>): Long? =
        getPreferredTrackerForManga(mangaId)?.takeIf { it in applicable }
            ?: priorityTrackerId.get().takeIf { it > 0 && it in applicable }
    // KNS <--
}
