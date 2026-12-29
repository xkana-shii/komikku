package eu.kanade.domain.source.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.sync.SyncPreferences
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import tachiyomi.domain.source.repository.SourceCategoryRepository

/**
 * SY-specific file
 */
@Inject
class DeleteSourceCategory(
    private val repository: SourceCategoryRepository,
    // KUN -->
    private val syncPreferences: SyncPreferences,
    // KUN <--
) {

    suspend fun await(category: String) {
        // KUN -->
        val deleted = repository.getCategoriesAsFlow().first()
            .firstOrNull { it.name.equals(category, ignoreCase = true) }
            ?: return
        // Queue the tombstone in the same non-cancellable step as the delete: a cancelled screen must
        // not leave the row gone on this device while a peer keeps it.
        withContext(NonCancellable) {
            repository.delete(deleted.id)
            if (syncPreferences.syncsItems() /* KNS --> */ || syncPreferences.syncsWithGoogleDrive() /* KNS <-- */) {
                syncPreferences.rememberDeletedSourceCategory(deleted.uid)
            }
        }
        // KUN <--
    }
}
