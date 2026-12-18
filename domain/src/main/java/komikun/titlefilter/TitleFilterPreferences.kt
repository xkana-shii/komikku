package komikun.titlefilter

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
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

    fun setGlobalConfig(config: TitleFilterConfig) {
        stripLeadingBrackets.set(config.stripLeadingBrackets)
        stripTrailingBrackets.set(config.stripTrailingBrackets)
        globalPatterns.set(encodePatterns(config.patterns))
    }

    fun sourceConfig(sourceId: Long): TitleFilterConfig {
        val raw = sourceConfigPreference(sourceId).get()
        if (raw.isBlank()) return TitleFilterConfig()
        return runCatching { json.decodeFromString<TitleFilterConfig>(raw) }
            .getOrElse { TitleFilterConfig() }
    }

    fun setSourceConfig(sourceId: Long, config: TitleFilterConfig) {
        sourceConfigPreference(sourceId).set(json.encodeToString(config))
    }

    fun isSourceOverrideEnabled(sourceId: Long): Boolean = sourceEnabledPreference(sourceId).get()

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

        fun sourceEnabledKey(sourceId: Long): String = "${KEY_PREFIX}source_${sourceId}_enabled"

        fun sourceConfigKey(sourceId: Long): String = "${KEY_PREFIX}source_$sourceId"

        fun isTitleFilterPreferenceKey(key: String): Boolean = key.startsWith(KEY_PREFIX)

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}
