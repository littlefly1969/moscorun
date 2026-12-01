package it.moscorun.app.ble.omron

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import androidx.annotation.RequiresApi
import it.moscorun.app.server.MoscoRunServer
import it.moscorun.app.server.ReadResult
import it.moscorun.app.settings.AppPreferences
import it.moscorun.app.settings.KeystoreTokenCipher
import it.moscorun.app.settings.SecureSettings
import it.moscorun.app.settings.TokenState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** A single coordinator serializes capture, local decisions and replay across the UI and background worker. */
@RequiresApi(31)
@SuppressLint("MissingPermission")
internal class OmronCoordinator(context: Context) {
    private val context = context.applicationContext
    private val settings = SecureSettings(this.context)
    private val cipher = KeystoreTokenCipher("moscorun-omron-key")
    private val prefs = AppPreferences(this.context)

    data class Candidate(val name: String, val address: String)
    data class State(val profile: LocalOmronProfile?, val records: List<LocalOmronRecord>, val configured: Boolean)
    data class SyncReport(val message: String, val retry: Boolean = false)
    private data class Session(val scope: String, val api: MoscoRunServer)

    private fun session(): Session? {
        val url = settings.serverUrl ?: return null
        val token = (settings.tokenState() as? TokenState.Available)?.token ?: return null
        return Session(digest("omron-scope-v1\u0000$url\u0000$token"), MoscoRunServer(url, token))
    }

    private fun adapter(): BluetoothAdapter = requireNotNull(context.getSystemService(BluetoothManager::class.java)?.adapter) {
        "Bluetooth non disponibile."
    }

    private fun device(address: String): BluetoothDevice = adapter().getRemoteDevice(address)

    fun state(): State {
        val session = session() ?: return State(null, emptyList(), false)
        return OmronLocalStore(context).use { store ->
            val p = store.profile(session.scope)
            State(p, p?.let { store.records(it) }.orEmpty(), true)
        }
    }

    fun activeProfile(): LocalOmronProfile? = session()?.let { s ->
        OmronLocalStore(context).use { it.profile(s.scope) }
    }

    fun lastStatus(): String? = session()?.let { s ->
        context.getSharedPreferences("omron-status", Context.MODE_PRIVATE).getString(s.scope, null)
    }

    suspend fun discover(): List<Candidate> {
        check(hasPermissions(context)) { "Concedere i permessi Bluetooth." }
        val bluetooth = adapter()
        check(bluetooth.isEnabled) { "Attivare Bluetooth." }
        val scanner = requireNotNull(bluetooth.bluetoothLeScanner)
        val results = ConcurrentHashMap<String, Candidate>()
        val error = AtomicInteger()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.scanRecord?.deviceName ?: result.device.name ?: ""
                val advertised = result.scanRecord?.serviceUuids.orEmpty().any { it.uuid == OmronProtocol.service }
                if (advertised || name.contains("omron", true) || name.contains("blesmart", true) || name.contains("hem-", true)) {
                    results[result.device.address] = Candidate(name.ifBlank { "OMRON Bluetooth" }, result.device.address)
                }
            }

            override fun onScanFailed(errorCode: Int) { error.set(errorCode) }
        }
        scanner.startScan(callback)
        try { delay(8_000) } finally { scanner.stopScan(callback) }
        check(error.get() == 0) { "Scansione Bluetooth fallita." }
        return results.values.sortedBy { it.address }
    }

    suspend fun createDraft(address: String, slot: Int, zone: String, exclusive: Boolean) = lock.withLock {
        val s = requireNotNull(session()) { "Configurare prima il server." }
        require(BluetoothAdapter.checkBluetoothAddress(address) && slot in 1..2)
        ZoneId.of(zone)
        OmronLocalStore(context).use { store ->
            check(store.profile(s.scope) == null) { "Revocare prima l'assegnazione esistente." }
            val key = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val sealed = try { Base64.getEncoder().encodeToString(cipher.seal(key)) } finally { key.fill(0) }
            store.saveProfile(LocalOmronProfile(s.scope, UUID.randomUUID().toString(), address,
                digest("omron-cuff-v1:" + address.uppercase(java.util.Locale.ROOT)), slot, zone, exclusive, false, sealed))
        }
    }

    suspend fun pairAndBind(): String = lock.withLock {
        check(hasPermissions(context)) { "Concedere i permessi Bluetooth." }
        val s = requireNotNull(session())
        OmronLocalStore(context).use { store ->
            var p = requireNotNull(store.profile(s.scope))
            check(!p.revoked)
            if (!p.paired) {
                val key = cipher.open(Base64.getDecoder().decode(p.sealedKey))
                try { OmronReader(context).pair(device(p.address), key) } finally { key.fill(0) }
                p = p.copy(paired = true)
                store.saveProfile(p)
            }
            if (p.confirmedAt != null) return@use "Profilo già associato."
            check(session()?.scope == s.scope)
            when (val result = s.api.bindOmron(p.assignment, p.cuffKey, p.userSlot, p.exclusive)) {
                is ReadResult.Failed -> result.message
                is ReadResult.Ok -> {
                    val remote = result.value
                    check(remote.id == p.assignment && remote.cuffKey == p.cuffKey &&
                        remote.slot == p.userSlot && remote.exclusive == p.exclusive && !remote.revoked)
                    check(session()?.scope == s.scope)
                    store.saveProfile(p.copy(confirmedAt = remote.confirmedAt))
                    "Profilo associato. La prima lettura richiede la verifica dello storico."
                }
            }
        }
    }

    suspend fun setAutomatic(enabled: Boolean) = lock.withLock {
        val s = requireNotNull(session())
        OmronLocalStore(context).use { store ->
            val p = requireNotNull(store.profile(s.scope))
            check(p.confirmedAt != null && !p.revoked)
            store.saveProfile(p.copy(automatic = enabled))
        }
    }

    suspend fun revoke(): String = lock.withLock {
        val s = requireNotNull(session())
        OmronLocalStore(context).use { store ->
            val p = requireNotNull(store.profile(s.scope))
            // Pause capture even if the network is currently unavailable.
            store.saveProfile(p.copy(automatic = false, revoked = true))
            when (val response = s.api.revokeOmron(p.assignment)) {
                is ReadResult.Ok -> {
                    store.remove(p)
                    "Assegnazione revocata. Lo storico già archiviato sul server resta invariato."
                }
                is ReadResult.Failed -> {
                    if (response.kind == it.moscorun.app.server.Failure.NOT_FOUND && p.confirmedAt == null) {
                        // A draft may never have reached the server; verify that this is a real endpoint before clearing.
                        when (val profiles = s.api.omronProfiles()) {
                            is ReadResult.Ok -> if (profiles.value.none { it.id == p.assignment }) {
                                store.remove(p)
                                "Bozza rimossa."
                            } else response.message
                            is ReadResult.Failed -> response.message
                        }
                    } else response.message
                }
            }
        }
    }

    suspend fun approve(key: String, offset: ZoneOffset? = null) = lock.withLock {
        val s = requireNotNull(session())
        OmronLocalStore(context).use { store ->
            val p = requireNotNull(store.profile(s.scope))
            check(p.confirmedAt != null && !p.revoked)
            val record = store.records(p, LocalOmronStatus.REVIEW).singleOrNull { it.key == key }
                ?: error("Misura non in attesa di verifica.")
            val local = LocalDateTime.parse(requireNotNull(record.localTime))
            val offsets = ZoneId.of(p.zone).rules.getValidOffsets(local)
            val chosen = offset ?: offsets.singleOrNull()
            require(chosen != null && chosen in offsets) { "Selezionare esplicitamente il fuso orario della misura." }
            val time = OffsetDateTime.of(local, chosen)
            check(!time.toInstant().isAfter(record.receivedAt))
            check(store.transition(p, key, LocalOmronStatus.REVIEW, LocalOmronStatus.PENDING,
                measuredAt = time.toString(), manual = true))
        }
    }

    suspend fun exclude(key: String) = lock.withLock {
        val s = requireNotNull(session())
        OmronLocalStore(context).use { store ->
            val p = requireNotNull(store.profile(s.scope))
            val item = store.records(p).singleOrNull { it.key == key } ?: error("Misura non trovata.")
            check(item.status in setOf(LocalOmronStatus.REVIEW, LocalOmronStatus.INVALID, LocalOmronStatus.BLOCKED, LocalOmronStatus.PENDING)) {
                "Per misure già inviate utilizzare l'esclusione sul server."
            }
            check(store.transition(p, key, item.status, LocalOmronStatus.EXCLUDED))
        }
    }

    /** Acquisition does not depend on network. Upload rechecks the server binding and never sends quarantined data. */
    suspend fun sync(read: Boolean, background: Boolean): SyncReport {
        val scope = session()?.scope
        val result = syncCore(read, background)
        if (scope != null && session()?.scope == scope) {
            context.getSharedPreferences("omron-status", Context.MODE_PRIVATE).edit()
                .putString(scope, "${Instant.now()} · ${result.message}").apply()
        }
        return result
    }

    private suspend fun syncCore(read: Boolean, background: Boolean): SyncReport = lock.withLock {
        val s = session() ?: return@withLock SyncReport("Server non configurato.")
        OmronLocalStore(context).use { store ->
            val p = store.profile(s.scope) ?: return@use SyncReport("OMRON non associato.")
            if (p.revoked || p.confirmedAt == null) return@use SyncReport("Assegnazione OMRON non attiva.")
            val networkAllowed = !prefs.unmeteredOnly ||
                context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == false
            var canUpload = false
            if (networkAllowed) {
                when (val remote = s.api.omronProfiles()) {
                    is ReadResult.Ok -> {
                        if (remote.value.none { it.id == p.assignment && it.cuffKey == p.cuffKey &&
                                it.slot == p.userSlot && it.exclusive == p.exclusive && !it.revoked }) {
                            store.saveProfile(p.copy(automatic = false, revoked = true))
                            return@use SyncReport("Assegnazione revocata o non riconosciuta dal server.")
                        }
                        canUpload = true
                    }
                    is ReadResult.Failed -> {
                        if (remote.unauthorized || remote.kind == it.moscorun.app.server.Failure.NOT_FOUND) {
                            return@use SyncReport(remote.message)
                        }
                    }
                }
            }

            var message = ""
            if (read && (!background || p.automatic)) {
                if (!hasPermissions(context)) message = "Permessi Bluetooth mancanti."
                else {
                    try {
                        val key = cipher.open(Base64.getDecoder().decode(p.sealedKey))
                        val records = try { OmronReader(context).read(device(p.address), p.userSlot, key) }
                            finally { key.fill(0) }
                        check(session()?.scope == s.scope)
                        val received = Instant.now()
                        store.stage(p, records.map { localRecord(p, it, received) })
                        message = "Lettura memoria completata. "
                    } catch (_: TimeoutCancellationException) {
                        message = "Misuratore non raggiungibile. "
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        message = "Lettura OMRON non completata. Verificare Bluetooth, alimentazione e associazione. "
                    }
                }
            }

            val pending = store.records(p, LocalOmronStatus.PENDING)
            if (!canUpload) return@use SyncReport(message + "${pending.size} misure in coda, server non disponibile.",
                pending.isNotEmpty())
            var sent = 0
            for (record in pending) {
                check(session()?.scope == s.scope)
                when (val result = s.api.uploadOmron(p.assignment, record.memorySlot, record.raw,
                    requireNotNull(record.measuredAt), record.manual)) {
                    is ReadResult.Ok -> {
                        store.transition(p, record.key, LocalOmronStatus.PENDING, LocalOmronStatus.SYNCED, serverId = result.value)
                        sent++
                    }
                    is ReadResult.Failed -> {
                        if (result.transient || result.unauthorized || result.kind == it.moscorun.app.server.Failure.NOT_FOUND) {
                            return@use SyncReport(message + result.message, result.transient)
                        }
                        store.transition(p, record.key, LocalOmronStatus.PENDING, LocalOmronStatus.BLOCKED, detail = result.message)
                    }
                }
            }
            SyncReport(message + "$sent misure confermate dal server; ${store.records(p, LocalOmronStatus.REVIEW).size} da verificare.")
        }
    }

    private fun localRecord(p: LocalOmronProfile, native: OmronReader.NativeRecord, received: Instant): LocalOmronRecord {
        val hex = native.nativeBytes.joinToString("") { "%02x".format(it) }
        val reading = (native.decoded as? Hem7322Record.Valid)?.reading
            ?: return LocalOmronRecord(native.fingerprint, native.memorySlot, hex, null, null, received,
                null, null, null, false, false, LocalOmronStatus.INVALID,
                detail = (native.decoded as? Hem7322Record.Invalid)?.reason ?: "Record non valido")
        val offsets = ZoneId.of(p.zone).rules.getValidOffsets(reading.localTime)
        val time = offsets.singleOrNull()?.let { OffsetDateTime.of(reading.localTime, it) }
        val decision = OmronAttribution.evaluate(OmronAttributionInput(p.scope, p.cuffKey, p.userSlot,
            native.fingerprint, time?.toInstant(), received), OmronProfileBinding(p.scope, p.cuffKey,
            p.userSlot, p.assignment, requireNotNull(p.confirmedAt), p.exclusive && p.baselineDone))
        val status = when {
            offsets.isEmpty() || time?.toInstant()?.isAfter(received) == true -> LocalOmronStatus.INVALID
            OmronAttribution.eligibleForUpload(decision) -> LocalOmronStatus.PENDING
            else -> LocalOmronStatus.REVIEW
        }
        return LocalOmronRecord(native.fingerprint, native.memorySlot, hex, reading.localTime.toString(),
            time?.toString(), received, reading.systolic, reading.diastolic, reading.pulse,
            reading.movement, reading.irregularHeartbeat, status,
            detail = if (offsets.size > 1) "Orario ambiguo: selezionare l'offset." else null)
    }

    companion object {
        private val lock = Mutex()
        val permissions = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        fun hasPermissions(context: Context): Boolean = Build.VERSION.SDK_INT >= 31 &&
            permissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

        private fun digest(value: String) =
            MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
