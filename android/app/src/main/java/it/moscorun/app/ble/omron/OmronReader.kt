package it.moscorun.app.ble.omron

import android.bluetooth.BluetoothDevice
import android.content.Context
import androidx.annotation.RequiresApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.security.MessageDigest

/** Data comes from exactly one authorized profile, and is returned only after a complete read. */
@RequiresApi(31)
class OmronReader(private val context: Context) {
    data class NativeRecord(val memorySlot: Int, val decoded: Hem7322Record, val fingerprint: String, val nativeBytes: ByteArray)

    /** Key provisioning must be called only after explicit physical confirmation by the user. */
    suspend fun pair(device: BluetoothDevice, key: ByteArray) = session(device) { link ->
        link.subscribe(OmronProtocol.receive.first())
        link.subscribe(OmronProtocol.unlock)
        var entered = false
        for (attempt in 0 until 10) {
            val response = link.unlock(OmronProtocol.enterPairing())
            if (response.size >= 2 && response[0] == 0x82.toByte() && response[1] == 0.toByte()) {
                entered = true
                break
            }
            delay(1000)
        }
        check(entered) { "Attivare la modalità -P- del misuratore" }
        OmronProtocol.checkUnlockReply(link.unlock(OmronProtocol.programKey(key)), 0x80)
        // Complete the pairing session without touching measurement or settings memory.
        OmronProtocol.receive.drop(1).forEach { link.subscribe(it) }
        OmronProtocol.checkReply(link.frame(OmronProtocol.begin()), 0x80)
        OmronProtocol.checkReply(link.frame(OmronProtocol.end()), 0x8f)
    }

    suspend fun read(device: BluetoothDevice, userSlot: Int, key: ByteArray): List<NativeRecord> = session(device) { link ->
        val plan = Hem7322Memory.readPlan(userSlot)
        link.subscribe(OmronProtocol.unlock)
        OmronProtocol.checkUnlockReply(link.unlock(OmronProtocol.authenticate(key)), 0x81)
        OmronProtocol.receive.forEach { link.subscribe(it) }
        OmronProtocol.checkReply(link.frame(OmronProtocol.begin()), 0x80)
        val records = mutableListOf<NativeRecord>()
        for (block in plan) {
            val data = OmronProtocol.readReply(link.frame(OmronProtocol.read(userSlot, block)), block)
            for (offset in data.indices step Hem7322Memory.RECORD_SIZE) {
                val slot = block.firstSlot + offset / Hem7322Memory.RECORD_SIZE
                val raw = data.copyOfRange(offset, offset + Hem7322Memory.RECORD_SIZE)
                val decoded = Hem7322Memory.decode(userSlot, slot, raw)
                if (decoded != Hem7322Record.Empty) {
                    val fingerprint = MessageDigest.getInstance("SHA-256").digest(byteArrayOf(slot.toByte()) + raw).joinToString("") { "%02x".format(it) }
                    records += NativeRecord(slot, decoded, fingerprint, raw)
                }
            }
        }
        OmronProtocol.checkReply(link.frame(OmronProtocol.end()), 0x8f)
        records
    }

    private suspend fun <T> session(device: BluetoothDevice, operation: suspend (OmronGatt) -> T): T =
        sessionLock.withLock {
            withTimeout(180_000) {
                val link = OmronGatt(context.applicationContext, device)
                try {
                    link.open()
                    operation(link)
                } finally {
                    link.close()
                }
            }
        }

    private companion object {
        val sessionLock = Mutex()
    }
}
