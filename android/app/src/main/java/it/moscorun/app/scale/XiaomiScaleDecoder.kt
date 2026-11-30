package it.moscorun.app.scale

/** Xiaomi 0x181B service data, 13-byte format. No assumptions about the scale clock. */
data class ScaleReading(val weightKg: Double, val impedanceOhm: Int?)

object XiaomiScaleDecoder {
    fun decode(data: ByteArray): ScaleReading? {
        if (data.size != 13) return null
        fun b(i: Int) = data[i].toInt() and 255
        fun u16(i: Int) = b(i) or (b(i + 1) shl 8)
        val flags = b(1)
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
}
