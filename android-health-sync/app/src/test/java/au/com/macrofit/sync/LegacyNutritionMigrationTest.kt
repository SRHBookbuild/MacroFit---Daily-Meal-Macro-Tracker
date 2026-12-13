package au.com.macrofit.sync

import org.junit.Assert.*
import org.junit.Test

class LegacyNutritionMigrationTest {
    private val app = "au.com.macrofit.sync"

    @Test fun includesOldAndDeletedJournalPositions() {
        assertEquals("db-id", LegacyNutritionMigration.cleanupRecordId(app, app, "macrofit-2020-02-29-dinner-91", "db-id"))
        assertEquals("second-id", LegacyNutritionMigration.cleanupRecordId(app, app, "macrofit-2026-11-10-snack-0", "second-id"))
    }

    @Test fun excludesAnotherAppUnrelatedRecordsAndMalformedIds() {
        val old = "macrofit-2020-02-29-dinner-0"
        assertNull(LegacyNutritionMigration.cleanupRecordId(app, "com.other.app", old, "db-id"))
        assertNull(LegacyNutritionMigration.cleanupRecordId(app, app, old, ""))
        listOf(null, "manual", "macrofit-v2-2020-02-29-dinner-0", "macrofit-2021-02-29-dinner-0",
            "macrofit-2020-02-29-late-0", "$old-extra", "macrofit-2020-02-29-dinner-2147483648"
        ).forEach { assertNull(LegacyNutritionMigration.cleanupRecordId(app, app, it, "db-id")) }
    }

    @Test fun requiresConsentFromTheActiveAccount() {
        assertFalse(LegacyNutritionMigration.hasConsent("owner-a", null))
        assertFalse(LegacyNutritionMigration.hasConsent("owner-a", "owner-b"))
        assertTrue(LegacyNutritionMigration.hasConsent("owner-a", "owner-a"))
    }
}
