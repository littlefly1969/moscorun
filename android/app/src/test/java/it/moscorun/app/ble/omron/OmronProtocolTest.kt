package it.moscorun.app.ble.omron

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class OmronProtocolTest {
    @Test fun `read command is confined to the authorized slot`() {
        val first = Hem7322Memory.readPlan(1).first()
        assertArrayEquals(byteArrayOf(8, 1, 0, 2, 0xac.toByte(), 56, 0, 0x9f.toByte()),
            OmronProtocol.read(1, first))
        assertThrows(IllegalArgumentException::class.java) { OmronProtocol.read(2, first) }
    }

    @Test fun `only complete header-only empty replies stand for erased memory`() {
        val block = Hem7322Memory.readPlan(1).first()
        val frame = byteArrayOf(8, 0x81.toByte(), 0, 2, 0xac.toByte(), 56, 0, 0x1f)
        assertArrayEquals(ByteArray(56) { 0xff.toByte() }, OmronProtocol.readReply(frame, block))
        val partial = byteArrayOf(9, 0x81.toByte(), 0, 2, 0xac.toByte(), 56, 5, 0, 0)
        partial[8] = partial.fold(0) { a, byte -> a xor (byte.toInt() and 255) }.toByte()
        assertThrows(IllegalArgumentException::class.java) { OmronProtocol.readReply(partial, block) }
    }

    @Test fun `fragments out of order are assembled and validated`() {
        val block = Hem7322Memory.readPlan(1).first()
        val frame = ByteArray(64).apply {
            this[0] = 64
            this[1] = 0x81.toByte()
            this[3] = 2
            this[4] = 0xac.toByte()
            this[5] = 56
            for (i in 6..61) this[i] = i.toByte()
            this[63] = fold(0) { a, b -> a xor (b.toInt() and 255) }.toByte()
        }
        val assembly = OmronProtocol.FrameAssembler()
        assertNull(assembly.accept(2, frame.copyOfRange(32, 48)))
        assertNull(assembly.accept(0, frame.copyOfRange(0, 16)))
        assertNull(assembly.accept(3, frame.copyOfRange(48, 64)))
        val result = requireNotNull(assembly.accept(1, frame.copyOfRange(16, 32)))
        assertEquals(56, OmronProtocol.readReply(result, block).size)
        assertThrows(IllegalArgumentException::class.java) {
            OmronProtocol.readReply(result, Hem7322Memory.readPlan(2).first())
        }
        result[10] = 0
        assertThrows(IllegalArgumentException::class.java) { OmronProtocol.readReply(result, block) }
    }
}
