package mihon.core.migration

interface Migration {
    /** Begin version of this Migration */
    val version: Float

    suspend operator fun invoke(migrationContext: MigrationContext): Boolean

    val isAlways: Boolean
        get() = version == ALWAYS

    // KUN -->
    /**
     * Whether this migration still runs when an earlier migration in the same run failed.
     *
     * Normal migrations never opt in: a normal or repair failure stops downstream normal migrations
     * so they never run against a half-migrated state. Repair migrations are independent, idempotent
     * cleanups and still run after such a failure, while the failed version stays pending for the
     * next launch. An `isAlways` migration exception is different: it does not stop independent
     * normal migrations, but it fails the run, blocks completion, and prevents advancing the stored
     * version to the target so the setup task retries on the next launch.
     */
    val runsAfterFailure: Boolean
        get() = false
    // KUN <--

    companion object {
        const val ALWAYS = -1f

        fun of(version: Float, action: suspend (MigrationContext) -> Boolean): Migration = object : Migration {
            override val version: Float = version

            override suspend operator fun invoke(migrationContext: MigrationContext): Boolean {
                return action(migrationContext)
            }
        }
    }
}
