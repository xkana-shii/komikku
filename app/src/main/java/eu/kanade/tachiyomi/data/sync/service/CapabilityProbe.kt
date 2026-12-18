package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.domain.sync.SyncPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import logcat.LogPriority
import logcat.logcat
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/**
 * SY-specific file
 *
 * Ported from TachiyomiSY (jobobby04/TachiyomiSY#1722). A SyncYomi server answers
 * `GET /api/sync/v2/capabilities` with the features it implements. The answer is cached per host and
 * refreshed daily, so a server upgraded in place is noticed without a reinstall.
 */
private val PROBE_MAX_AGE = 24.hours

/** The feature that makes a server store and echo client-defined sync items. */
internal const val CAPABILITY_ITEMS = "items"

// KUN -->
/** The feature that lets a server keep the manga fields an upload leaves out. */
internal const val CAPABILITY_KNOWN_FIELDS = "known-fields"
// KUN <--

/** What a server answered about itself: whether it speaks protocol v2, and whether it lists items. */
internal data class ServerCapabilities(
    val v2: Boolean,
    val items: Boolean,
    // KUN -->
    /** The field kinds the server keeps unlisted fields for; empty without `known-fields`. */
    val knownFieldKinds: Set<String> = emptySet(),
    /** Every feature string the server listed. */
    val features: Set<String> = emptySet(),
    // KUN <--
)

@Serializable
private data class CapabilitiesBody(
    val features: List<String> = emptyList(),
    // KUN -->
    val knownFields: KnownFieldsBody? = null,
    // KUN <--
)

// KUN -->
@Serializable
private data class KnownFieldsBody(val kinds: List<String> = emptyList())

/**
 * What a capabilities body says. An empty or unreadable body is an old-style v2 server with no
 * features; `knownFields.kinds` is read only when the server lists the `known-fields` feature.
 */
internal fun capabilitiesOf(body: String?): ServerCapabilities {
    val unknown = ServerCapabilities(v2 = true, items = false)
    if (body.isNullOrBlank()) return unknown
    val listed = try {
        capabilitiesJson.decodeFromString(CapabilitiesBody.serializer(), body)
    } catch (_: IllegalArgumentException) {
        return unknown
    }
    val features = listed.features.toSet()
    return ServerCapabilities(
        v2 = true,
        items = CAPABILITY_ITEMS in features,
        knownFieldKinds = listed.knownFields?.kinds.orEmpty()
            .toSet()
            .takeIf { CAPABILITY_KNOWN_FIELDS in features }
            .orEmpty(),
        features = features,
    )
}
// KUN <--

private val capabilitiesJson = Json { ignoreUnknownKeys = true }

/**
 * Reads the server capabilities once per host and again after a day, so a server upgraded later is
 * noticed. A failed refresh on a host already probed keeps the cached values; on a host that was
 * never probed (or asked to re-probe explicitly) it is raised, since there is nothing to fall back
 * to. A server that starts listing items asks for a full sync, because a delta never returns the
 * items other devices wrote before this device's cursor.
 */
internal class CapabilityProbe(
    private val syncPreferences: SyncPreferences,
    private val fetch: suspend () -> ServerCapabilities,
    private val now: () -> Instant = Clock.System::now,
) {

    /**
     * @param force re-probe the current host even though a fresh answer is cached, for an explicit
     * repair action; its failure is raised rather than answered from the cache.
     */
    suspend fun supportsV2(force: Boolean = false): Boolean {
        val host = syncPreferences.clientHost.get()
        val sameHost = syncPreferences.v2ProbedHost.get() == host
        // KUN -->
        val knowsFeatures = syncPreferences.serverKnownFieldKinds.isSet() && syncPreferences.serverFeatures.isSet()
        if (!force && sameHost && !isStale() && knowsFeatures) {
            return syncPreferences.serverSupportsV2.get()
        }
        // KUN <--

        val capabilities = try {
            fetch()
        } catch (e: Exception) {
            if (e is CancellationException || !sameHost || force) throw e
            logcat(LogPriority.WARN) { "SyncYomi capabilities not refreshed: ${e.message}" }
            return syncPreferences.serverSupportsV2.get()
        }
        val hadItems = sameHost && syncPreferences.serverSupportsItems.get()
        if (capabilities.items && !hadItems) syncPreferences.fullSyncRequested.set(true)
        syncPreferences.v2ProbedHost.set(host)
        syncPreferences.serverSupportsV2.set(capabilities.v2)
        syncPreferences.serverSupportsItems.set(capabilities.items)
        // KUN -->
        syncPreferences.serverKnownFieldKinds.set(capabilities.knownFieldKinds)
        syncPreferences.serverFeatures.set(capabilities.features)
        // KUN <--
        syncPreferences.v2ProbedAtMillis.set(now().toEpochMilliseconds())
        logcat(LogPriority.INFO) {
            "SyncYomi server supports protocol v2: ${capabilities.v2}, items: ${capabilities.items}"
        }
        return capabilities.v2
    }

    /** A probe stored before the time was kept counts as stale, so it is asked again once. */
    private fun isStale(): Boolean {
        val probedAtMillis = syncPreferences.v2ProbedAtMillis.get()
        if (probedAtMillis <= 0L) return true
        return now() - Instant.fromEpochMilliseconds(probedAtMillis) > PROBE_MAX_AGE
    }
}
