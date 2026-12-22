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
     * Normal migrations never opt in: a failure stops the chain so later dependencies do not run
     * against a half-migrated state. Repair migrations are independent, idempotent cleanups and
     * must still run after a failure, while the failed migration stays pending for the next launch.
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
