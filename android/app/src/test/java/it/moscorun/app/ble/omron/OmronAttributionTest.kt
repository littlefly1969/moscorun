package it.moscorun.app.ble.omron

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class OmronAttributionTest {
    private val cutoff = Instant.parse("2026-12-01T10:00:00Z")
    private val binding = OmronProfileBinding("account-a", "device-a", 1, "assignment-a", cutoff, true)
    private val input = OmronAttributionInput("account-a", "device-a", 1, "record-a",
        cutoff.plusSeconds(60), cutoff.plusSeconds(120))
    private val approval = OmronRecordDecision("account-a", "device-a", 1, "assignment-a", "record-a", true)

    @Test fun `historical and boundary records never auto import`() {
        for (time in listOf(cutoff.minusSeconds(1), cutoff)) {
            val historic = input.copy(measuredAt = time)
            assertEquals(OmronAttributionResult.REVIEW_REQUIRED, OmronAttribution.evaluate(historic, binding))
            assertEquals(OmronAttributionResult.CONFIRMED_BY_USER,
                OmronAttribution.evaluate(historic, binding, listOf(approval)))
        }
    }

    @Test fun `future import requires explicit exclusive use`() {
        assertEquals(OmronAttributionResult.ASSIGNED_PROFILE, OmronAttribution.evaluate(input, binding))
        assertEquals(OmronAttributionResult.REVIEW_REQUIRED,
            OmronAttribution.evaluate(input, binding.copy(exclusiveUseConfirmed = false)))
    }

    @Test fun `wrong account device or profile and revoked bindings are blocked`() {
        for (other in listOf(input.copy(accountScope = "other"), input.copy(deviceKey = "other"), input.copy(userSlot = 2))) {
            assertEquals(OmronAttributionResult.BLOCKED_PROFILE, OmronAttribution.evaluate(other, binding, listOf(approval)))
        }
        assertEquals(OmronAttributionResult.BLOCKED_PROFILE, OmronAttribution.evaluate(input, null))
        assertEquals(OmronAttributionResult.BLOCKED_PROFILE,
            OmronAttribution.evaluate(input, binding.copy(revokedAt = cutoff.plusSeconds(1))))
    }

    @Test fun `historical approval does not follow a new assignment or another record`() {
        val history = input.copy(measuredAt = cutoff.minusSeconds(1))
        assertEquals(OmronAttributionResult.REVIEW_REQUIRED,
            OmronAttribution.evaluate(history, binding.copy(assignmentId = "new"), listOf(approval)))
        assertEquals(OmronAttributionResult.REVIEW_REQUIRED,
            OmronAttribution.evaluate(history.copy(recordKey = "other"), binding, listOf(approval)))
    }

    @Test fun `exclusion wins and bad clocks cannot be approved`() {
        assertEquals(OmronAttributionResult.EXCLUDED,
            OmronAttribution.evaluate(input, binding, listOf(approval, approval.copy(confirmed = false))))
        for (time in listOf(null, input.receivedAt.plusSeconds(1))) {
            assertEquals(OmronAttributionResult.BLOCKED_CLOCK,
                OmronAttribution.evaluate(input.copy(measuredAt = time), binding, listOf(approval)))
        }
        for (result in OmronAttributionResult.entries) {
            if (result == OmronAttributionResult.CONFIRMED_BY_USER || result == OmronAttributionResult.ASSIGNED_PROFILE) {
                assertTrue(OmronAttribution.eligibleForUpload(result))
            } else {
                assertFalse(OmronAttribution.eligibleForUpload(result))
            }
        }
    }
}
