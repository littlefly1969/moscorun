package it.moscorun.app.ble.omron

import java.time.DateTimeException
import java.time.LocalDateTime

/** The HEM-7322T stores a local clock value, not an instant. Do not assign the phone's current offset. */
data class Hem7322Reading(
    val userSlot: Int,
    val memorySlot: Int,
    val localTime: LocalDateTime,
    val systolic: Int,
    val diastolic: Int,
    val pulse: Int,
    val movement: Boolean,
    val irregularHeartbeat: Boolean,
)

sealed interface Hem7322Record {
    data object Empty : Hem7322Record
    data class Invalid(val reason: String) : Hem7322Record
    data class Valid(val reading: Hem7322Reading) : Hem7322Record
}

/** Read-only memory layout for the HEM-7322T family; physical HEM-7322T-E validation still required. */
object Hem7322Memory {
    const val RECORD_SIZE = 14
    const val RECORDS_PER_USER = 100
    const val BLOCK_SIZE = 56

    data class ReadBlock(val address: Int, val size: Int, val firstSlot: Int)

    /** Only the explicitly assigned profile may be read. No settings or calibration addresses. */
    fun readPlan(userSlot: Int): List<ReadBlock> {
        val start = when (userSlot) {
            1 -> 0x02ac
            2 -> 0x0824
            else -> throw IllegalArgumentException("Invalid user slot")
        }
        val slotsPerBlock = BLOCK_SIZE / RECORD_SIZE
        return (0 until RECORDS_PER_USER step slotsPerBlock).map { slot ->
            ReadBlock(start + slot * RECORD_SIZE, minOf(slotsPerBlock, RECORDS_PER_USER - slot) * RECORD_SIZE, slot)
        }
    }

    /** Reject invalid timestamps rather than attributing historical data to a guessed instant. */
    fun decode(userSlot: Int, memorySlot: Int, bytes: ByteArray): Hem7322Record {
        require(userSlot in 1..2 && memorySlot in 0 until RECORDS_PER_USER)
        if (bytes.size != RECORD_SIZE) return Hem7322Record.Invalid("record-size")
        val b = bytes.map { it.toInt() and 0xff }
        if (b.all { it == 0xff }) return Hem7322Record.Empty
        val systolic = b[1] + 25
        val diastolic = b[0]
        val pulse = b[3]
        if (diastolic == 0 || pulse == 0 || systolic <= diastolic) {
            return Hem7322Record.Invalid("invalid-pressure-or-pulse")
        }
        val second = b[7] and 0x3f
        val local = try {
            LocalDateTime.of(
                2000 + b[2], (b[4] shr 2) and 0x0f,
                ((b[4] and 3) shl 3) or (b[5] shr 5),
                b[5] and 0x1f, ((b[6] and 0x0f) shl 2) or (b[7] shr 6), second,
            )
        } catch (_: DateTimeException) {
            return Hem7322Record.Invalid("invalid-device-clock")
        }
        return Hem7322Record.Valid(Hem7322Reading(
            userSlot, memorySlot, local, systolic, diastolic, pulse,
            b[4] and 0x80 != 0, b[4] and 0x40 != 0,
        ))
    }
}
