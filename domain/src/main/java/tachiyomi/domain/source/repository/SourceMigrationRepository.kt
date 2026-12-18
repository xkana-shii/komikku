package tachiyomi.domain.source.repository

/**
 * Repoints rows that reference a source when a source's id changes (the delegated E-Hentai /
 * NHentai migrations).
 */
interface SourceMigrationRepository {

    /**
     * Moves every manga, merged entry, saved search and feed that referenced [oldId] to [newId].
     */
    suspend fun migrateSource(newId: Long, oldId: Long)

    // KUN -->
    /**
     * Moves Hitomi rows from [oldId] to [newId], canonicalising their URLs and merging any row that
     * collides on `(source_id, remote_url)` (and any saved search that collides on
     * `(source, name)`) instead of failing the unique constraint. Children, history, merge entries
     * and the user fields follow the surviving row.
     */
    suspend fun migrateHitomiSource(newId: Long, oldId: Long)
    // KUN <--
}
