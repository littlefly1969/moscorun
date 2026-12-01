package it.moscorun.app.ble.omron

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.LocalDateTime

class Hem7322RecordTest {
    // Synthetic protocol fixture, not a physical-device capture.
    private fun fixture() = byteArrayOf(
        80, 99, 26, 72, 0xf0.toByte(), 0x28, 3, 0xde.toByte(), 0, 0, 0, 0, 0, 0,
    )

    @Test fun `decodes pressure pulse flags and original local clock`() {
        val actual = Hem7322Memory.decode(2, 17, fixture())
        assertEquals(
            Hem7322Record.Valid(Hem7322Reading(2, 17, LocalDateTime.of(2026, 12, 1, 8, 15, 30),
                124, 80, 72, true, true)),
            actual,
        )
    }

    @Test fun `empty truncated and invalid clock are distinct`() {
        assertEquals(Hem7322Record.Empty, Hem7322Memory.decode(1, 0, ByteArray(14) { -1 }))
        assertEquals(Hem7322Record.Invalid("record-size"), Hem7322Memory.decode(1, 0, ByteArray(13)))
        val malformed = fixture().also { it[7] = 0xff.toByte() }
        assertEquals(Hem7322Record.Invalid("invalid-device-clock"), Hem7322Memory.decode(1, 0, malformed))
    }

    @Test fun `read plans stay inside the selected user memory`() {
        for ((user, start) in listOf(1 to 0x02ac, 2 to 0x0824)) {
            val plan = Hem7322Memory.readPlan(user)
            assertEquals(25, plan.size)
            assertEquals(1400, plan.sumOf { it.size })
            assertEquals(start, plan.first().address)
            assertEquals(start + 1400, plan.last().address + plan.last().size)
            assertEquals((0 until 100 step 4).toList(), plan.map { it.firstSlot })
        }
        assertThrows(IllegalArgumentException::class.java) { Hem7322Memory.readPlan(3) }
    }
}
