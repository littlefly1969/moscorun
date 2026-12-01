package it.moscorun.app.scale

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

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
    // Public XMTZC05HM advertisement from hassio-addons issue #14, UUID prefix 1b18 omitted.
    private fun observed() = "0226e40709060d2605e9015a37".chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun publicHardwarePacket() {
        assertEquals(ScaleReading(70.85, 489), XiaomiScaleDecoder.decode(observed()))
    }

    @Test fun stableIdForSameDeviceAndScaleTimeButNotDifferentDevicesOrTimes() {
        val frame = observed()
        val at = Instant.parse("2020-09-06T13:38:05Z")
        val key = XiaomiScaleDecoder.eventId(frame, "AA", at, ZoneOffset.UTC)
        assertNotNull(key)
        assertEquals(key, XiaomiScaleDecoder.eventId(frame, "AA", at.plusSeconds(5), ZoneOffset.UTC))
        assertNotEquals(key, XiaomiScaleDecoder.eventId(frame, "BB", at, ZoneOffset.UTC))
        val next = frame.copyOf().apply { this[8] = 6 }
        assertNotEquals(key, XiaomiScaleDecoder.eventId(next, "AA", at, ZoneOffset.UTC))
        assertNull(XiaomiScaleDecoder.eventId(frame, "AA", at.plusSeconds(601), ZoneOffset.UTC))
        assertNull(XiaomiScaleDecoder.eventId(packet(), "AA", at, ZoneOffset.UTC))
    }
    @Test fun ambiguousClockFlagDoesNotDiscardValidWeight() {
        val frame = observed().apply { this[1] = 0x66 }
        assertEquals(ScaleReading(70.85,489), XiaomiScaleDecoder.decode(frame))
        assertNull(XiaomiScaleDecoder.eventId(frame, "AA", Instant.parse("2020-09-06T13:38:05Z"), ZoneOffset.UTC))
    }
    @Test fun pounds() {
        val value = requireNotNull(XiaomiScaleDecoder.decode(packet(unit=3,weight=16500)))
        assertEquals(74.84274105, value.weightKg, 0.000001)
    }
}
