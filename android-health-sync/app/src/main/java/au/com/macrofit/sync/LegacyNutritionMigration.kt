package au.com.macrofit.sync

import java.time.LocalDate

internal object LegacyNutritionMigration {
    private val positionalId = Regex("""macrofit-([+-]?[0-9]{4,10}-[0-9]{2}-[0-9]{2})-(breakfast|lunch|dinner|snack)-(0|[1-9][0-9]{0,9})""")

    fun isPositionalId(id: String?): Boolean {
        val match = id?.let(positionalId::matchEntire) ?: return false
        return runCatching { LocalDate.parse(match.groupValues[1]); match.groupValues[3].toInt() }.isSuccess
    }

    fun cleanupRecordId(packageName: String, origin: String, clientId: String?, recordId: String): String? =
        recordId.takeIf { it.isNotBlank() && packageName == origin && isPositionalId(clientId) }

    fun hasConsent(activeOwner: String, approvalOwner: String?): Boolean = activeOwner == approvalOwner
}
