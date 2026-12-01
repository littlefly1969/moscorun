package it.moscorun.app.ble.omron

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeout
import java.util.UUID

/** An isolated GATT session. All operations are serial, timed and correlated; disconnect aborts the session. */
@RequiresApi(31)
@SuppressLint("MissingPermission")
internal class OmronGatt(private val context: Context, private val device: BluetoothDevice) {
    private sealed interface Event {
        data object Connected : Event
        data object Discovered : Event
        data class Descriptor(val characteristic: UUID, val status: Int) : Event
        data class Written(val characteristic: UUID, val status: Int) : Event
        data class Notification(val characteristic: UUID, val data: ByteArray) : Event
        data class Disconnected(val status: Int) : Event
    }

    private val events = Channel<Event>(128)
    private var connection: BluetoothGatt? = null
    private val callback = object : BluetoothGattCallback() {
        private fun emit(event: Event) {
            if (events.trySend(event).isFailure) events.close(IllegalStateException("Buffer BLE interrotto"))
        }

        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) emit(Event.Connected)
            else if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) emit(Event.Disconnected(status))
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) emit(Event.Discovered) else emit(Event.Disconnected(status))
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            emit(Event.Descriptor(descriptor.characteristic.uuid, status))
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            emit(Event.Written(characteristic.uuid, status))
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            emit(Event.Notification(characteristic.uuid, value.copyOf()))
        }

        @Suppress("DEPRECATION")
        @Deprecated("Compatibility callback for Android 12")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) emit(Event.Notification(characteristic.uuid, characteristic.value.copyOf()))
        }
    }

    private fun gatt() = checkNotNull(connection)
    private fun characteristic(id: UUID): BluetoothGattCharacteristic =
        requireNotNull(gatt().getService(OmronProtocol.service)?.getCharacteristic(id)) { "Servizio OMRON incompatibile" }

    private suspend fun next(): Event {
        val event = events.receive()
        check(event !is Event.Disconnected) { "Connessione OMRON terminata" }
        return event
    }

    private suspend fun await(predicate: (Event) -> Boolean) = withTimeout(12_000) {
        while (!predicate(next())) { /* Ignore unrelated notifications, not a second outstanding operation. */ }
    }

    suspend fun open() {
        check(context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED)
        connection = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        await { it == Event.Connected }
        check(gatt().discoverServices())
        await { it == Event.Discovered }
        // Verify all required characteristics before any command.
        (OmronProtocol.receive + OmronProtocol.transmit + OmronProtocol.unlock).forEach { characteristic(it) }
    }

    @Suppress("DEPRECATION")
    suspend fun subscribe(id: UUID) {
        val c = characteristic(id)
        val d = requireNotNull(c.getDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")))
        check(gatt().setCharacteristicNotification(c, true))
        val value = if (c.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0)
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE else BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        val started = if (Build.VERSION.SDK_INT >= 33) gatt().writeDescriptor(d, value) == BluetoothStatusCodes.SUCCESS
        else {
            d.value = value
            gatt().writeDescriptor(d)
        }
        check(started)
        await {
            if (it is Event.Descriptor && it.characteristic == id) {
                check(it.status == BluetoothGatt.GATT_SUCCESS)
                true
            } else false
        }
    }

    @Suppress("DEPRECATION")
    private fun write(id: UUID, bytes: ByteArray) {
        val c = characteristic(id)
        val started = if (Build.VERSION.SDK_INT >= 33) {
            gatt().writeCharacteristic(c, bytes, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
        } else {
            c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            c.value = bytes
            gatt().writeCharacteristic(c)
        }
        check(started) { "Invio comando OMRON fallito" }
    }

    /** Notifications may arrive before the write acknowledgement; retain them in this request, not the next. */
    private suspend fun exchange(id: UUID, bytes: ByteArray, parse: (Event.Notification) -> ByteArray?): ByteArray =
        withTimeout(15_000) {
            write(id, bytes)
            var acknowledged = false
            var response: ByteArray? = null
            while (!acknowledged || response == null) {
                when (val event = next()) {
                    is Event.Written -> if (event.characteristic == id) {
                        check(event.status == BluetoothGatt.GATT_SUCCESS) { "Comando OMRON rifiutato" }
                        acknowledged = true
                    }
                    is Event.Notification -> if (response == null) response = parse(event)
                    else -> Unit
                }
            }
            requireNotNull(response)
        }

    suspend fun unlock(command: ByteArray): ByteArray = exchange(OmronProtocol.unlock, command) {
        it.data.takeIf { _ -> it.characteristic == OmronProtocol.unlock }
    }

    suspend fun frame(command: ByteArray): ByteArray {
        val assembly = OmronProtocol.FrameAssembler()
        return exchange(OmronProtocol.transmit, command) {
            val channel = OmronProtocol.receive.indexOf(it.characteristic)
            if (channel < 0) null else assembly.accept(channel, it.data)
        }
    }

    fun close() {
        // Never send another command after a failed or cancelled exchange.
        connection?.let { gatt ->
            try { gatt.disconnect() } finally { gatt.close() }
        }
        connection = null
        events.close()
    }
}
