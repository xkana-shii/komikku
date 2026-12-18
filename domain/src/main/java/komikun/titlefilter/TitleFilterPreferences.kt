package komikun.titlefilter

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

@Inject
@SingleIn(AppScope::class)
class TitleFilterPreferences(
    private val preferenceStore: PreferenceStore,
) {
    val stripLeadingBrackets: Preference<Boolean> = preferenceStore.getBoolean(
        KEY_STRIP_LEADING_BRACKETS,
        false,
    )

    val stripTrailingBrackets: Preference<Boolean> = preferenceStore.getBoolean(
        KEY_STRIP_TRAILING_BRACKETS,
        false,
    )

    private val globalPatterns: Preference<String> = preferenceStore.getString(KEY_PATTERNS, "[]")

    fun globalConfig(): TitleFilterConfig = TitleFilterConfig(
        stripLeadingBrackets = stripLeadingBrackets.get(),
        stripTrailingBrackets = stripTrailingBrackets.get(),
        patterns = decodePatterns(globalPatterns.get()),
    )

    fun globalConfigChanges(): Flow<TitleFilterConfig> = combine(
        stripLeadingBrackets.changes(),
        stripTrailingBrackets.changes(),
        globalPatterns.changes(),
    ) { leading, trailing, patterns ->
        TitleFilterConfig(
            stripLeadingBrackets = leading,
            stripTrailingBrackets = trailing,
            patterns = decodePatterns(patterns),
        )
    }.distinctUntilChanged()

    fun setGlobalConfig(config: TitleFilterConfig) {
        stripLeadingBrackets.set(config.stripLeadingBrackets)
        stripTrailingBrackets.set(config.stripTrailingBrackets)
        globalPatterns.set(encodePatterns(config.patterns))
    }

    fun sourceConfig(sourceId: Long): TitleFilterConfig =
        decodeSourceConfig(sourceConfigPreference(sourceId).get())

    fun sourceConfigChanges(sourceId: Long): Flow<TitleFilterConfig> =
        sourceConfigPreference(sourceId).changes()
            .map { decodeSourceConfig(it) }
            .distinctUntilChanged()

    fun setSourceConfig(sourceId: Long, config: TitleFilterConfig) {
        sourceConfigPreference(sourceId).set(json.encodeToString(config))
    }

    fun isSourceOverrideEnabled(sourceId: Long): Boolean = sourceEnabledPreference(sourceId).get()

    fun sourceOverrideEnabledChanges(sourceId: Long): Flow<Boolean> =
        sourceEnabledPreference(sourceId).changes()

    fun setSourceOverrideEnabled(sourceId: Long, enabled: Boolean) {
        sourceEnabledPreference(sourceId).set(enabled)
    }

    fun sourceOverrideEnabledPreference(sourceId: Long): Preference<Boolean> =
        sourceEnabledPreference(sourceId)

    fun resolve(sourceId: Long?): TitleFilterConfig {
        if (sourceId != null && isSourceOverrideEnabled(sourceId)) {
            return sourceConfig(sourceId)
        }
        return globalConfig()
    }

    fun filter(title: String, sourceId: Long?): String =
        TitleFilterEngine.filter(title, resolve(sourceId))

    private fun sourceEnabledPreference(sourceId: Long): Preference<Boolean> =
        preferenceStore.getBoolean(sourceEnabledKey(sourceId), false)

    private fun sourceConfigPreference(sourceId: Long): Preference<String> =
        preferenceStore.getString(sourceConfigKey(sourceId), "")

    private fun decodeSourceConfig(raw: String): TitleFilterConfig {
        if (raw.isBlank()) return TitleFilterConfig()
        return runCatching { json.decodeFromString<TitleFilterConfig>(raw) }
            .getOrElse { TitleFilterConfig() }
    }

    private fun decodePatterns(raw: String): List<TitleFilterPattern> {
        if (raw.isBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<TitleFilterPattern>>(raw) }
            .getOrElse { emptyList() }
    }

    private fun encodePatterns(patterns: List<TitleFilterPattern>): String =
        json.encodeToString(patterns)

    companion object {
        const val KEY_PREFIX = "pref_title_filter_"
        const val KEY_STRIP_LEADING_BRACKETS = KEY_PREFIX + "strip_leading_brackets"
        const val KEY_STRIP_TRAILING_BRACKETS = KEY_PREFIX + "strip_trailing_brackets"
        const val KEY_PATTERNS = KEY_PREFIX + "patterns"

        private const val SOURCE_KEY_PREFIX = KEY_PREFIX + "source_"
        private const val SOURCE_ENABLED_SUFFIX = "_enabled"

        private val GLOBAL_KEYS = setOf(
            KEY_STRIP_LEADING_BRACKETS,
            KEY_STRIP_TRAILING_BRACKETS,
            KEY_PATTERNS,
        )

        fun sourceEnabledKey(sourceId: Long): String = "$SOURCE_KEY_PREFIX${sourceId}${SOURCE_ENABLED_SUFFIX}"

        fun sourceConfigKey(sourceId: Long): String = "$SOURCE_KEY_PREFIX$sourceId"

        fun isTitleFilterPreferenceKey(key: String): Boolean = key.startsWith(KEY_PREFIX)

        fun isGlobalTitleFilterPreferenceKey(key: String): Boolean = key in GLOBAL_KEYS

        /**
         * True only for the per-source title-filter preferences:
         * `pref_title_filter_source_<id>` and `pref_title_filter_source_<id>_enabled`, where `<id>`
         * is a valid numeric source id.
         */
        fun isPerSourcePreferenceKey(key: String): Boolean {
            if (!key.startsWith(SOURCE_KEY_PREFIX)) return false
            val suffix = key.removePrefix(SOURCE_KEY_PREFIX)
            val idPart = suffix.removeSuffix(SOURCE_ENABLED_SUFFIX)
            if (idPart.isEmpty() || !idPart.all { it in '0'..'9' }) return false
            return idPart.toLongOrNull() != null
        }

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}
