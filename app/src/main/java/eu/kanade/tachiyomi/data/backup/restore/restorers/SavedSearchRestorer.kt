package eu.kanade.tachiyomi.data.backup.restore.restorers

import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import exh.EXHMigrations
import exh.util.nullIfBlank
import tachiyomi.domain.source.model.SavedSearch
import tachiyomi.domain.source.repository.SavedSearchRepository

@Inject
class SavedSearchRestorer(
    private val savedSearchRepository: SavedSearchRepository,
) {
    suspend fun restoreSavedSearches(
        backupSavedSearches: List<BackupSavedSearch>,
        // KUN -->
        /**
         * Whether the payload lists the whole saved-search order of every source it covers, as a
         * full backup or a full sync answer does. A SyncYomi v2 delta only carries the searches
         * that changed, so applying its `order` values would renumber unrelated searches.
         */
        orderIsComplete: Boolean = true,
        // KUN <--
    ) {
        if (backupSavedSearches.isEmpty()) return

        val currentSavedSearches = savedSearchRepository.getAll()

        // KUN -->
        val currentSavedSearchesMap = currentSavedSearches.associateBy { it.source to it.name }
        val toInsert = mutableListOf<SavedSearch>()

        val incomingSavedSearches = backupSavedSearches
            .map {
                // KMK -->
                EXHMigrations.migrateBackupSavedSearch(it)
                // KMK <--
            }
            // KUN -->
            // A restore payload can carry several saved searches that share a (source, name)
            // pair — pre-upgrade backups provably do, which is why migration 69 dedupes. The
            // unique index on saved_search(source, name) rejects the second row, and a throw
            // here aborts the whole restore (restoreSavedSearches runs first inside
            // BackupRestorer's coroutineScope) and therefore every sync run. Collapse the
            // incoming list first: the last row wins, matching upstream's upsert/overwrite
            // semantics, before merging with the current DB.
            .associateBy { it.source to it.name }
            .values
        // KUN <--

        incomingSavedSearches
            .forEach { backupSavedSearch ->
                val key = backupSavedSearch.source to backupSavedSearch.name
                val existing = currentSavedSearchesMap[key]
                val query = backupSavedSearch.query.nullIfBlank()
                val filtersJson = backupSavedSearch.filterList.nullIfBlank()?.takeUnless { it == "[]" }

                if (existing != null) {
                    if (existing.query != query || existing.filtersJson != filtersJson) {
                        savedSearchRepository.update(
                            id = existing.id,
                            name = existing.name,
                            query = query,
                            filtersJson = filtersJson,
                        )
                    }
                } else {
                    toInsert.add(
                        SavedSearch(
                            id = -1,
                            source = backupSavedSearch.source,
                            name = backupSavedSearch.name,
                            query = query,
                            filtersJson = filtersJson,
                            searchOrder = backupSavedSearch.order,
                        ),
                    )
                }
            }

        if (toInsert.isNotEmpty()) {
            savedSearchRepository.insertAll(toInsert)
        }

        // The upsert keeps the order of searches that already exist, so arrange them in the backup's order afterwards.
        if (orderIsComplete) {
            incomingSavedSearches
                .groupBy { it.source }
                .forEach { (source, searches) ->
                    val idsByName = savedSearchRepository.getBySourceId(source).associateBy { it.name }
                    val orderedIds = searches
                        .sortedBy { it.order }
                        .mapNotNull { idsByName[it.name]?.id }
                    savedSearchRepository.updateAllOrders(orderedIds, source)
                }
        }
        // KUN <--
    }
}
