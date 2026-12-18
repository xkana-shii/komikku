package eu.kanade.presentation.more.settings.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.fragment.app.FragmentActivity
import eu.kanade.core.preference.asState
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.more.settings.screen.browse.ExtensionStoresScreen
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil.authenticate
import kotlinx.serialization.Serializable
import mihon.app.di.appGraph
import mihon.core.navigation.ExtensionStoresRoute
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.SavedSearchesRoute
import mihon.core.navigation.SourceCategoryRoute
import mihon.core.navigation.TitleFilterPatternsRoute
import mihon.core.navigation.TitleFilterSourceOverridesRoute
import mihon.domain.extension.interactor.GetExtensionStoreCountAsFlow
import mihon.domain.extension.model.ContentWarning
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.manga.model.ContentRating
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState

@Serializable
data object SettingsBrowseScreen : SearchableSettings {

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.browse

    @Composable
    override fun getPreferences(): List<Preference> {
        val context = LocalContext.current
        val navigator = LocalNavigator.current

        val sourcePreferences = remember { context.appGraph.sourcePreferences }
        val getExtensionStoreCountAsFlow = remember { context.appGraph.getExtensionStoreCountAsFlow }
        // KUN -->
        val titleFilterPreferences = remember { context.appGraph.titleFilterPreferences }
        val titleFilterConfig = titleFilterPreferences.globalConfig()
        // KUN <--

        val reposCount by getExtensionStoreCountAsFlow().collectAsState(0)

        // SY -->
        val scope = rememberCoroutineScope()
        val hideFeedTab by remember { context.appGraph.uiPreferences.hideFeedTab.asState(scope) }
        val uiPreferences = remember { context.appGraph.uiPreferences }
        // SY <--
        // KMK -->
        val relatedMangasInOverflow by uiPreferences.expandRelatedMangas.collectAsState()
        // KMK <--
        return listOf(
            // SY -->
            Preference.PreferenceGroup(
                title = stringResource(MR.strings.label_sources),
                preferenceItems = listOf(
                    // KMK -->
                    Preference.PreferenceItem.SwitchPreference(
                        preference = sourcePreferences.relatedMangas,
                        title = stringResource(KMR.strings.pref_source_related_mangas),
                        subtitle = stringResource(KMR.strings.pref_source_related_mangas_summary),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = uiPreferences.expandRelatedMangas,
                        title = stringResource(KMR.strings.pref_expand_related_mangas),
                        subtitle = stringResource(KMR.strings.pref_expand_related_mangas_summary),
                        visible = sourcePreferences.relatedMangas.get(),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = uiPreferences.relatedMangasInOverflow,
                        visible = !relatedMangasInOverflow,
                        title = stringResource(KMR.strings.put_related_mangas_in_overflow),
                        subtitle = stringResource(KMR.strings.put_related_mangas_in_overflow_summary),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = uiPreferences.showHomeOnRelatedMangas,
                        title = stringResource(KMR.strings.pref_show_home_on_related_mangas),
                        subtitle = stringResource(KMR.strings.pref_show_home_on_related_mangas_summary),
                        visible = sourcePreferences.relatedMangas.get(),
                    ),
                    // KMK <--
                    // KNS -->
                    Preference.PreferenceItem.SwitchPreference(
                        preference = uiPreferences.showSequelPrequel,
                        title = stringResource(KMR.strings.pref_sequel_prequel),
                        subtitle = stringResource(KMR.strings.pref_sequel_prequel_summary),
                    ),
                    // KNS <--
                    run {
                        // KUN -->
                        // The categories live in the database now: SourceCategoriesToDatabaseMigration
                        // deletes `sourcesTabCategories`, so counting it would always show zero.
                        val count by remember { context.appGraph.sourceCategoryRepository.getCategoriesAsFlow() }
                            .collectAsState(emptyList())
                        // KUN <--
                        Preference.PreferenceItem.TextPreference(
                            title = stringResource(MR.strings.action_edit_categories),
                            subtitle = pluralStringResource(MR.plurals.num_categories, count.size, count.size),
                            onClick = {
                                navigator.push(SourceCategoryRoute)
                            },
                        )
                    },
                    Preference.PreferenceItem.SwitchPreference(
                        preference = sourcePreferences.sourcesTabCategoriesFilter,
                        title = stringResource(SYMR.strings.pref_source_source_filtering),
                        subtitle = stringResource(SYMR.strings.pref_source_source_filtering_summery),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = sourcePreferences.sourcesTabShowCategoryCounts,
                        title = stringResource(SYMR.strings.pref_source_category_counts),
                        subtitle = stringResource(SYMR.strings.pref_source_category_counts_summary),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = uiPreferences.useNewSourceNavigation,
                        title = stringResource(SYMR.strings.pref_source_navigation),
                        subtitle = stringResource(SYMR.strings.pref_source_navigation_summery),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = sourcePreferences.allowLocalSourceHiddenFolders,
                        title = stringResource(SYMR.strings.pref_local_source_hidden_folders),
                        subtitle = stringResource(SYMR.strings.pref_local_source_hidden_folders_summery),
                    ),
                ),
            ),
            Preference.PreferenceGroup(
                title = stringResource(SYMR.strings.feed),
                preferenceItems = listOf(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = uiPreferences.hideFeedTab,
                        title = stringResource(SYMR.strings.pref_hide_feed),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = uiPreferences.feedTabInFront,
                        title = stringResource(SYMR.strings.pref_feed_position),
                        subtitle = stringResource(SYMR.strings.pref_feed_position_summery),
                        visible = hideFeedTab.not(),
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(SYMR.strings.saved_searches_manage),
                        onClick = {
                            navigator.push(SavedSearchesRoute)
                        },
                    ),
                    // KMK -->
                    Preference.PreferenceItem.SwitchPreference(
                        preference = sourcePreferences.hideInLibraryFeedItems,
                        title = stringResource(MR.strings.pref_hide_in_library_items),
                    ),
                    // KMK <--
                ),
            ),
            // SY <--
            Preference.PreferenceGroup(
                title = stringResource(MR.strings.label_sources),
                preferenceItems = listOf(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = sourcePreferences.hideInLibraryItems,
                        title = stringResource(MR.strings.pref_hide_in_library_items),
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(MR.strings.extensionStores),
                        subtitle = pluralStringResource(MR.plurals.num_repos, reposCount.toInt(), reposCount),
                        onClick = {
                            navigator.push(ExtensionStoresRoute)
                        },
                    ),
                ),
            ),
            // KUN -->
            Preference.PreferenceGroup(
                title = stringResource(KMR.strings.pref_title_filter_title),
                preferenceItems = listOf(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = titleFilterPreferences.stripLeadingBrackets,
                        title = stringResource(KMR.strings.pref_title_filter_strip_leading_brackets),
                        subtitle = stringResource(KMR.strings.pref_title_filter_strip_leading_brackets_summary),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = titleFilterPreferences.stripTrailingBrackets,
                        title = stringResource(KMR.strings.pref_title_filter_strip_trailing_brackets),
                        subtitle = stringResource(KMR.strings.pref_title_filter_strip_trailing_brackets_summary),
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(KMR.strings.pref_title_filter_patterns),
                        subtitle = stringResource(
                            KMR.strings.pref_title_filter_patterns_summary,
                            titleFilterConfig.patterns.size,
                        ),
                        onClick = {
                            navigator.push(TitleFilterPatternsRoute(sourceId = null))
                        },
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(KMR.strings.pref_title_filter_source_overrides),
                        subtitle = stringResource(KMR.strings.pref_title_filter_source_overrides_summary),
                        onClick = {
                            navigator.push(TitleFilterSourceOverridesRoute)
                        },
                    ),
                ),
            ),
            // KUN <--
            Preference.PreferenceGroup(
                title = stringResource(MR.strings.pref_category_extensions),
                preferenceItems = listOf(
                    Preference.PreferenceItem.MultiSelectListPreference(
                        preference = sourcePreferences.enabledContentWarnings,
                        entries = mapOf(
                            ContentWarning.SAFE to stringResource(MR.strings.ext_content_warning_safe),
                            ContentWarning.MIXED to stringResource(MR.strings.ext_content_warning_mixed),
                            ContentWarning.NSFW to stringResource(MR.strings.ext_content_warning_nsfw),
                        ),
                        title = stringResource(MR.strings.pref_allowed_content_warnings),
                        subtitleProvider = { value, entries ->
                            remember(value, entries) {
                                entries.filterKeys { it in value }.values.joinToString()
                            }
                                .takeUnless { it.isBlank() }
                                ?: stringResource(MR.strings.none)
                        },
                        onValueChanged = { newValue ->
                            val added = newValue - sourcePreferences.enabledContentWarnings.get()
                            if (added.any { it != ContentWarning.SAFE }) {
                                (context as FragmentActivity).authenticate(
                                    title = context.stringResource(MR.strings.pref_allowed_content_warnings),
                                )
                            } else {
                                true
                            }
                        },
                    ),
                    Preference.PreferenceItem.ListPreference(
                        preference = sourcePreferences.maxContentRating,
                        entries = mapOf(
                            ContentRating.Everyone to stringResource(MR.strings.content_rating_everyone),
                            ContentRating.Teen to stringResource(MR.strings.content_rating_teen),
                            ContentRating.Mature to stringResource(MR.strings.content_rating_mature),
                            ContentRating.Adults to stringResource(MR.strings.content_rating_adults),
                        ),
                        title = stringResource(MR.strings.pref_max_content_rating),
                        onValueChanged = { newValue ->
                            if (newValue > sourcePreferences.maxContentRating.get()) {
                                (context as FragmentActivity).authenticate(
                                    title = context.stringResource(MR.strings.pref_max_content_rating),
                                )
                            } else {
                                true
                            }
                        },
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = sourcePreferences.applyContentWarningsToInstalled,
                        title = stringResource(MR.strings.pref_apply_content_warnings_to_installed),
                        subtitle = stringResource(MR.strings.pref_apply_content_warnings_to_installed_summary),
                        onValueChanged = { newValue ->
                            if (newValue) {
                                true
                            } else {
                                (context as FragmentActivity).authenticate(
                                    title = context.stringResource(
                                        MR.strings.pref_apply_content_warnings_to_installed,
                                    ),
                                )
                            }
                        },
                    ),
                    Preference.PreferenceItem.InfoPreference(stringResource(MR.strings.content_warnings_info)),
                ),
            ),
        )
    }
}
