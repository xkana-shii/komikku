package tachiyomi.data

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn

@ContributesTo(AppScope::class)
@BindingContainer
object DatabaseBindings {

    // KUN -->
    // The generated schema lives in this module; expose it so the app's driver bindings do not
    // have to reference the generated `Database` type directly.
    @Provides
    @SingleIn(AppScope::class)
    fun providesSchema(): SqlSchema<QueryResult.AsyncValue<Unit>> = Database.Schema
    // KUN <--

    @Provides
    @SingleIn(AppScope::class)
    fun providesDatabase(driver: SqlDriver): Database {
        return Database(
            driver = driver,
            historyAdapter = History.Adapter(
                read_atAdapter = InstantColumnAdapter,
            ),
            mangaAdapter = Manga.Adapter(
                remote_genreAdapter = StringListColumnAdapter,
                remote_statusAdapter = MangaStatusColumnAdapter,
                remote_update_strategyAdapter = UpdateStrategyColumnAdapter,
                remote_memoAdapter = MemoColumnAdapter,
                remote_alt_titlesAdapter = StringListColumnAdapter,
                remote_content_ratingAdapter = ContentRatingColumnAdapter,
                remote_ratingAdapter = MangaRatingColumnAdapter,
                remote_external_linksAdapter = ExternalLinksColumnAdapter,
                remote_extra_infoAdapter = ExtraInfoColumnAdapter,
                remote_trackersAdapter = MangaTrackersColumnAdapter,
                remote_statsAdapter = MangaStatsColumnAdapter,
                user_favorite_atAdapter = InstantColumnAdapter,
                // SY -->
                user_genreAdapter = StringListColumnAdapter,
                // KNS -->
                user_alt_titlesAdapter = StringListColumnAdapter,
                // KNS <--
                // SY <--
                state_chapter_last_updateAdapter = InstantColumnAdapter,
                state_chapter_next_updateAdapter = LocalDateColumnAdapter,
                state_cover_last_modifiedAdapter = InstantColumnAdapter,
                // KNS -->
                user_blacklisted_chaptersAdapter = StringListColumnAdapter,
                user_scanlator_priorityAdapter = StringListColumnAdapter,
                user_scanlator_range_rulesAdapter = StringListColumnAdapter,
                // KNS <--
            ),
            chapterAdapter = Chapter.Adapter(
                remote_scanlatorsAdapter = StringListColumnAdapter,
                remote_volumeAdapter = MangaOrdinalColumnAdapter,
                remote_numberAdapter = MangaOrdinalColumnAdapter,
                remote_unlock_atAdapter = InstantColumnAdapter,
                remote_thumbnailAdapter = ChapterThumbnailColumnAdapter,
                remote_statsAdapter = ChapterStatsColumnAdapter,
                remote_date_uploadAdapter = InstantColumnAdapter,
                remote_memoAdapter = MemoColumnAdapter,
                user_last_page_readAdapter = IntColumnAdapter,
                state_date_fetchAdapter = InstantColumnAdapter,
            ),
            manga_trackAdapter = Manga_track.Adapter(
                start_dateAdapter = TrackDateColumnAdapter,
                finish_dateAdapter = TrackDateColumnAdapter,
            ),
        )
    }
}
