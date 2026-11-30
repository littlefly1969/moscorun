package it.moscorun.app.scale

import org.junit.Assert.*
import org.junit.Test

class XiaomiScaleDecoderTest {
    private fun packet(unit: Int = 2, flags: Int = 0x22, weight: Int = 15000, ohm: Int = 485) =
        ByteArray(13).apply {
            this[0] = unit.toByte(); this[1] = flags.toByte()
            this[9] = ohm.toByte(); this[10] = (ohm shr 8).toByte()
            this[11] = weight.toByte(); this[12] = (weight shr 8).toByte()
        }

    @Test fun kilogramsAndImpedance() {
        assertEquals(ScaleReading(75.0,485), XiaomiScaleDecoder.decode(packet()))
    }
    @Test fun missingImpedanceIsNotReused() {
        assertEquals(ScaleReading(75.0,null), XiaomiScaleDecoder.decode(packet(flags=0x20)))
    }
    @Test fun rejectsInvalidOrUnstable() {
        listOf(ByteArray(12),packet(flags=2),packet(flags=0xa2),packet(unit=9),packet(weight=10),
            packet(ohm=0),packet(ohm=3000)).forEach { assertNull(XiaomiScaleDecoder.decode(it)) }
    }
    @Test fun pounds() {
        val value = requireNotNull(XiaomiScaleDecoder.decode(packet(unit=3,weight=16500)))
        assertEquals(74.84274105, value.weightKg, 0.000001)
    }
}
