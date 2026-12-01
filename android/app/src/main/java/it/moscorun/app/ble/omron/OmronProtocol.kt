package it.moscorun.app.ble.omron

/** Legacy HEM-7322T protocol. No command for writing measurement or settings memory is exposed. */
object OmronProtocol {
    val service = java.util.UUID.fromString("ecbe3980-c9a2-11e1-b1bd-0002a5d5c51b")
    val unlock = java.util.UUID.fromString("b305b680-aee7-11e1-a730-0002a5d5c51b")
    val receive = listOf("49123040-aee8-11e1-a74d-0002a5d5c51b", "4d0bf320-aee8-11e1-a0d9-0002a5d5c51b",
        "5128ce60-aee8-11e1-b84b-0002a5d5c51b", "560f1420-aee8-11e1-8184-0002a5d5c51b")
        .map(java.util.UUID::fromString)
    val transmit = java.util.UUID.fromString("db5b55e0-aee7-11e1-965e-0002a5d5c51b")

    private fun unsigned(value: Byte) = value.toInt() and 255
    private fun checksum(bytes: ByteArray) = bytes.fold(0) { acc, byte -> acc xor unsigned(byte) }

    fun begin(): ByteArray = byteArrayOf(8, 0, 0, 0, 0, 16, 0, 24)
    fun end(): ByteArray = byteArrayOf(8, 15, 0, 0, 0, 0, 0, 7)

    fun read(userSlot: Int, block: Hem7322Memory.ReadBlock): ByteArray {
        require(block in Hem7322Memory.readPlan(userSlot))
        val data = byteArrayOf(8, 1, 0, (block.address shr 8).toByte(), block.address.toByte(), block.size.toByte(), 0, 0)
        data[7] = checksum(data).toByte()
        return data
    }

    /** New keys are generated locally and programmed only on explicit user action in physical pairing mode. */
    fun enterPairing(): ByteArray = ByteArray(17).also { it[0] = 2 }
    fun programKey(key: ByteArray): ByteArray {
        require(key.size == 16)
        return byteArrayOf(0) + key
    }
    fun authenticate(key: ByteArray): ByteArray {
        require(key.size == 16)
        return byteArrayOf(1) + key
    }
    fun checkUnlockReply(reply: ByteArray, operation: Int) {
        require(reply.size >= 2 && unsigned(reply[0]) == operation && reply[1] == 0.toByte()) {
            "OMRON ha rifiutato l'associazione o la chiave."
        }
    }

    /** One assembler per request; channel index, packet length and XOR checksum are checked before use. */
    class FrameAssembler {
        private val chunks = arrayOfNulls<ByteArray>(4)
        fun accept(channel: Int, data: ByteArray): ByteArray? {
            require(channel in 0..3 && data.size in 1..16 && chunks[channel] == null) { "Frammento BLE non valido" }
            chunks[channel] = data.copyOf()
            val first = chunks[0] ?: return null
            val length = unsigned(first[0])
            require(length in 8..64) { "Lunghezza OMRON non valida" }
            val count = (length + 15) / 16
            require((count until 4).none { chunks[it] != null }) { "Canale OMRON inatteso" }
            if ((0 until count).any { chunks[it] == null }) return null
            val combined = (0 until count).flatMap { index ->
                val part = requireNotNull(chunks[index])
                require(part.size >= minOf(16, length - index * 16)) { "Frammento OMRON troncato" }
                if (index < count - 1) require(part.size == 16)
                part.toList()
            }.take(length).toByteArray()
            require(checksum(combined) == 0) { "Checksum OMRON errato" }
            return combined
        }
    }

    fun checkReply(frame: ByteArray, kind: Int) {
        require(frame.size >= 8 && unsigned(frame[0]) == frame.size && checksum(frame) == 0)
        require(unsigned(frame[1]) == kind && frame[2] == 0.toByte()) { "Risposta OMRON inattesa" }
        if (kind == 0x8f) require(frame[6] == 0.toByte()) { "Chiusura lettura OMRON fallita" }
    }

    fun readReply(frame: ByteArray, block: Hem7322Memory.ReadBlock): ByteArray {
        checkReply(frame, 0x81)
        val address = (unsigned(frame[3]) shl 8) or unsigned(frame[4])
        require(address == block.address && unsigned(frame[5]) == block.size) { "Risposta OMRON non correlata" }
        // Legacy devices represent an erased block by a header-only successful read.
        // A partial nonempty payload is never accepted as an erased block.
        if (frame.size == 8) return ByteArray(block.size) { 0xff.toByte() }
        require(frame.size == block.size + 8) { "Dati OMRON incompleti" }
        return frame.copyOfRange(6, 6 + block.size)
    }
}
