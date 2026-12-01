package it.moscorun.app.scale

import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** Xiaomi 0x181B service data, 13-byte format. No assumptions about the scale clock. */
data class ScaleReading(val weightKg: Double, val impedanceOhm: Int?)

object XiaomiScaleDecoder {
    fun decode(data: ByteArray): ScaleReading? {
        if (data.size != 13) return null
        fun b(i: Int) = data[i].toInt() and 255
        fun u16(i: Int) = b(i) or (b(i + 1) shl 8)
        val flags = b(1)
        // Bit 6 has conflicting interpretations in public decoders; it is not evidence of an object.
        // Accept valid measurements with an unset clock, and require explicit user attribution.
        if (flags and 0x20 == 0 || flags and 0x80 != 0) return null
        val kg = when (b(0)) {
            2 -> u16(11) / 200.0
            3 -> u16(11) / 100.0 * 0.45359237
            else -> return null
        }
        if (kg !in 2.0..300.0) return null
        val ohm = if (flags and 2 != 0) u16(9).takeIf { it in 1..2999 } ?: return null else null
        return ScaleReading(kg, ohm)
    }
    /** The scale's wall clock has no zone. Only use it for event identity if close to phone time.
     * The server measurement timestamp remains the original phone receipt time.
     */
    fun eventId(data: ByteArray, address: String, received: Instant, zone: ZoneId): String? {
        val reading = decode(data) ?: return null
        fun b(i: Int) = data[i].toInt() and 255
        if (b(1) and 0x40 != 0) return null
        val local = try {
            LocalDateTime.of(b(2) or (b(3) shl 8), b(4), b(5), b(6), b(7), b(8))
        } catch (_: java.time.DateTimeException) { return null }
        // Ambiguous or nonexistent local times (DST) are not reliable identifiers.
        val offsets = zone.rules.getValidOffsets(local)
        if (offsets.size != 1) return null
        val instant = local.toInstant(offsets.single())
        if (Duration.between(instant, received).abs() > Duration.ofMinutes(10)) return null
        val key = "$address|$local|${reading.weightKg}"
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        return "xiaomi-ble:$hash"
    }
}
