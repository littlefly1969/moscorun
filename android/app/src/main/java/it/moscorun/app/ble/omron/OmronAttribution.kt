package it.moscorun.app.ble.omron

import java.time.Instant

/** Opaque keys resolved by the authenticated application; never inferred from pressure or workout history. */
data class OmronProfileBinding(
    val accountScope: String,
    val deviceKey: String,
    val userSlot: Int,
    val assignmentId: String,
    val confirmedAt: Instant,
    val exclusiveUseConfirmed: Boolean = false,
    val revokedAt: Instant? = null,
) {
    init {
        require(accountScope.isNotBlank() && deviceKey.isNotBlank() && assignmentId.isNotBlank())
        require(userSlot in 1..2)
        require(revokedAt == null || !revokedAt.isBefore(confirmedAt))
    }
}

/** Record key must represent the immutable native measurement, not a mutable memory slot alone. */
data class OmronAttributionInput(
    val accountScope: String,
    val deviceKey: String,
    val userSlot: Int,
    val recordKey: String,
    val measuredAt: Instant?,
    val receivedAt: Instant,
)

data class OmronRecordDecision(
    val accountScope: String,
    val deviceKey: String,
    val userSlot: Int,
    val assignmentId: String,
    val recordKey: String,
    val confirmed: Boolean,
)

enum class OmronAttributionResult {
    BLOCKED_PROFILE,
    BLOCKED_CLOCK,
    EXCLUDED,
    REVIEW_REQUIRED,
    CONFIRMED_BY_USER,
    ASSIGNED_PROFILE,
}

/** Fail closed. Only confirmed records and explicitly exclusive future profiles are eligible for upload.
 * Assignment is not biometric proof. Decisions are scoped to one account, device, profile and assignment.
 */
object OmronAttribution {
    fun evaluate(
        input: OmronAttributionInput,
        binding: OmronProfileBinding?,
        decisions: Collection<OmronRecordDecision> = emptyList(),
    ): OmronAttributionResult {
        if (binding == null || binding.revokedAt != null ||
            input.accountScope != binding.accountScope || input.deviceKey != binding.deviceKey ||
            input.userSlot != binding.userSlot || input.recordKey.isBlank()
        ) return OmronAttributionResult.BLOCKED_PROFILE

        val matching = decisions.filter {
            it.accountScope == binding.accountScope && it.deviceKey == binding.deviceKey &&
                it.userSlot == binding.userSlot && it.assignmentId == binding.assignmentId &&
                it.recordKey == input.recordKey
        }
        // Conflicting decisions cannot enable ingestion. Explicit exclusion wins.
        if (matching.any { !it.confirmed }) return OmronAttributionResult.EXCLUDED
        val time = input.measuredAt ?: return OmronAttributionResult.BLOCKED_CLOCK
        if (time.isAfter(input.receivedAt) || binding.confirmedAt.isAfter(input.receivedAt)) {
            return OmronAttributionResult.BLOCKED_CLOCK
        }
        if (matching.any { it.confirmed }) return OmronAttributionResult.CONFIRMED_BY_USER
        // At the exact cutoff we cannot know which side of the assignment a record belongs to.
        if (time.isAfter(binding.confirmedAt) && binding.exclusiveUseConfirmed) {
            return OmronAttributionResult.ASSIGNED_PROFILE
        }
        return OmronAttributionResult.REVIEW_REQUIRED
    }

    fun eligibleForUpload(result: OmronAttributionResult): Boolean =
        result == OmronAttributionResult.CONFIRMED_BY_USER || result == OmronAttributionResult.ASSIGNED_PROFILE
}
