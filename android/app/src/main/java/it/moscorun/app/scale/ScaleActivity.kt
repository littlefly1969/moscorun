package it.moscorun.app.scale

import android.Manifest
import android.app.AlertDialog
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.work.await
import it.moscorun.app.server.MoscoRunServer
import it.moscorun.app.server.ReadResult
import it.moscorun.app.server.RemoteWeighing
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

/** Explicit foreground measurement session. One user confirmation creates one durable event. */
class ScaleActivity : ComponentActivity() {
    private val service = ParcelUuid.fromString("0000181b-0000-1000-8000-00805f9b34fb")
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("moscorun-scale-selection", Context.MODE_PRIVATE) }
    private lateinit var status: TextView
    private lateinit var history: TextView
    private lateinit var remoteHistory: TextView
    private val scope = MainScope()
    private lateinit var candidates: LinearLayout
    private lateinit var save: Button
    private var target: ScaleTarget? = null
    private var selected: String? = null
    private var reading: ScaleReading? = null
    private var measuredAt: Instant? = null
    private var eventId: String? = null
    private var serverReadings: List<RemoteWeighing> = emptyList()
    private var scanning = false
    private var saving = false
    private val seen = mutableSetOf<String>()
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (allowed()) startScan() else status.text = "Permessi Bluetooth non concessi."
    }
    private val timeout = Runnable {
        stopScan()
        val value = reading
        if (value != null) {
            status.text = String.format(Locale.ITALY, "%.2f kg · impedenza non ricevuta. Puoi salvare solo il peso o riprovare.", value.weightKg)
            save.isEnabled = true
        } else status.text = "Nessuna pesata stabile ricevuta. Ripeti la ricerca."
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        target = ScaleTarget.current(this)
        selected = target?.let { prefs.getString(it.scope, null) }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (16 * resources.displayMetrics.density).toInt()
            setPadding(p,p,p,p)
        }
        fun text(value: String) = TextView(this).apply { text = value; textSize = 17f; panel.addView(this) }
        fun button(value: String, action: () -> Unit) = Button(this).apply { text = value; setOnClickListener { action() }; panel.addView(this) }
        text("Xiaomi · Composizione corporea")
        status = text(if (target == null) "Configura prima il server." else "Seleziona la bilancia e sali a piedi nudi. Attendi la misura di impedenza.")
        button("Cerca / nuova pesata") { begin() }.isEnabled = target != null
        button("Cambia bilancia") {
            if (saving) return@button
            stopScan(); target?.let { prefs.edit().remove(it.scope).apply() }; selected = null; clearReading()
            candidates.removeAllViews(); status.text = "Seleziona un dispositivo durante la ricerca."
        }
        candidates = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; panel.addView(this) }
        save = button("Conferma e sincronizza la mia pesata") { persist() }.apply { isEnabled = false }
        button("Riprova sincronizzazione") { target?.let { ScaleWorker.schedule(this, it.scope) }; refreshHistory() }
        button("Aggiorna storico locale") { refreshHistory() }
        button("Analisi ultima pesata locale") { openComposition() }.isEnabled = target != null
        history = text("")
        button("Carica storico dal server (90 giorni)") { refreshRemoteHistory() }.isEnabled = target != null
        remoteHistory = text("Storico server non ancora caricato.")
        setContentView(ScrollView(this).apply { addView(panel) })
        refreshHistory()
        target?.let { t ->
            if (ScaleQueue(this).use { it.list(t.scope, pending = true).isNotEmpty() }) ScaleWorker.schedule(this, t.scope)
        }
    }

    private fun allowed(): Boolean = Build.VERSION.SDK_INT >= 31 &&
        checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
        checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun begin() {
        if (saving) return
        if (Build.VERSION.SDK_INT < 31) { status.text = "Acquisizione BLE disponibile da Android 12."; return }
        if (!allowed()) permissions.launch(arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT))
        else startScan()
    }

    @SuppressLint("MissingPermission")
    private fun startScan() {
        if (!allowed() || target?.scope != ScaleTarget.current(this)?.scope) return
        stopScan(); clearReading(); candidates.removeAllViews(); seen.clear()
        val scanner = getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner
        if (scanner == null) { status.text = "Bluetooth spento o non disponibile."; return }
        status.text = "Ricerca in corso: sali sulla bilancia."
        try {
            scanning = true
            scanner.startScan(listOf(ScanFilter.Builder().setServiceData(service, byteArrayOf()).build()),
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
            handler.postDelayed(timeout, 60_000)
        } catch (_: RuntimeException) { stopScan(); status.text = "Impossibile avviare la scansione Bluetooth." }
    }

    private fun clearReading() { reading = null; measuredAt = null; eventId = null; save.isEnabled = false }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        handler.removeCallbacks(timeout)
        if (!scanning) return
        scanning = false
        if (allowed()) runCatching { getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner?.stopScan(callback) }
    }

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            runOnUiThread { if (scanning) receive(result) }
        }
        override fun onScanFailed(errorCode: Int) {
            runOnUiThread { stopScan(); status.text = "Scansione non riuscita (codice $errorCode)." }
        }
    }

    @SuppressLint("MissingPermission")
    private fun receive(result: ScanResult) {
        if (!allowed()) { stopScan(); return }
        val data = result.scanRecord?.getServiceData(service) ?: return
        if (data.size != 13) return
        val address = result.device.address
        if (selected == null && seen.add(address)) {
            val name = result.scanRecord?.deviceName ?: "Bilancia BLE 181B"
            candidates.addView(Button(this).apply {
                text = "$name · $address"
                setOnClickListener {
                    selected = address
                    target?.let { prefs.edit().putString(it.scope, address).apply() }
                    candidates.removeAllViews(); clearReading()
                    status.text = "Bilancia selezionata. Attendi la pesata stabile."
                }
            })
        }
        if (selected != address) return
        val next = XiaomiScaleDecoder.decode(data) ?: return
        // Do not replace a complete impedance reading with a subsequent weight-only announcement.
        if (reading?.impedanceOhm != null) return
        reading = next
        val received = Instant.now()
        measuredAt = received
        eventId = XiaomiScaleDecoder.eventId(data, address, received, ZoneId.systemDefault())
        status.text = String.format(Locale.ITALY, "%.2f kg · %s", next.weightKg,
            next.impedanceOhm?.let { "$it Ω" } ?: "impedenza in attesa/non disponibile")
        save.isEnabled = next.impedanceOhm != null
        if (next.impedanceOhm != null) stopScan()
    }

    private fun persist(confirmedDuplicate: Boolean = false) {
        if (saving) return
        val t = target ?: return
        val value = reading ?: return
        val at = measuredAt ?: return
        if (ScaleTarget.current(this)?.scope != t.scope) {
            stopScan(); clearReading(); status.text = "Configurazione cambiata: riapri la schermata."; return
        }
        stopScan()
        // Assign fallback identity once, so a failed local confirmation can be safely retried.
        val stableId = eventId ?: ("xiaomi-ble:" + UUID.randomUUID()).also { eventId = it }
        if (!confirmedDuplicate) {
            val localMatch = ScaleQueue(this).use { q ->
                q.list(t.scope).any { e ->
                    e.id != stableId && e.state != "rejected" &&
                        ScaleDuplicatePolicy.possibleReplay(value, at, e.reading, Instant.parse(e.measuredAt))
                }
            }
            val remoteMatch = serverReadings.any { e ->
                val remoteTime = runCatching { java.time.OffsetDateTime.parse(e.measuredAt).toInstant() }.getOrNull()
                remoteTime != null && e.attribution != "Rejected" &&
                    ScaleDuplicatePolicy.possibleReplay(value, at, ScaleReading(e.weightKg, e.impedanceOhm), remoteTime)
            }
            if (localMatch || remoteMatch) {
                AlertDialog.Builder(this).setTitle("Possibile pesata duplicata")
                    .setMessage("Una pesata simile è già presente negli ultimi minuti. Salva solo se si tratta davvero di una nuova misura.")
                    .setPositiveButton("È una nuova pesata") { _, _ -> persist(confirmedDuplicate = true) }
                    .setNegativeButton("Annulla", null).show()
                return
            }
        }
        saving = true
        save.isEnabled = false
        status.text = "Salvataggio in corso…"
        scope.launch {
            try {
                val stored = withContext(Dispatchers.IO) {
                    // Register persistent recovery before the database transaction.
                    ScaleWorker.ensureRecovery(applicationContext, t.scope).await()
                    check(ScaleTarget.current(applicationContext)?.scope == t.scope)
                    ScaleQueue(applicationContext).use { it.add(t.scope, value, at, stableId) }
                }
                clearReading()
                ScaleWorker.schedule(this@ScaleActivity, t.scope)
                status.text = when (stored.state) {
                    "synced" -> "Pesata già sincronizzata: nessun duplicato creato."
                    "rejected" -> "Pesata già registrata localmente, ma rifiutata dal server."
                    else -> "Pesata salvata sul telefono; invio in coda."
                }
                refreshHistory()
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) {
                status.text = "Salvataggio o pianificazione non riusciti. Controlla lo storico e riprova."
                save.isEnabled = reading != null
            } finally { saving = false }
        }
    }

    private fun refreshHistory() {
        val t = target ?: return
        if (ScaleTarget.current(this)?.scope != t.scope) { history.text = "Configurazione cambiata."; return }
        history.text = ScaleQueue(this).use { q ->
            q.list(t.scope).joinToString("\n\n", prefix = "Ultime pesate acquisite da questo telefono\n") { e ->
                val state = when (e.state) { "synced" -> "sincronizzata"; "rejected" -> "rifiutata dal server"; else -> "in coda" }
                String.format(Locale.ITALY, "%s · %.2f kg · %s · %s", e.measuredAt, e.reading.weightKg,
                    e.reading.impedanceOhm?.let { "$it Ω" } ?: "impedenza assente", state)
            }
        }
    }

    private fun openComposition() {
        val t = target ?: return
        if (ScaleTarget.current(this)?.scope != t.scope) return
        val latest = ScaleQueue(this).use { it.list(t.scope).firstOrNull { event -> event.state != "rejected" } }
        if (latest == null) status.text = "Nessuna pesata locale confermata disponibile per l'analisi."
        else showScaleComposition(this, latest)
    }

    private fun refreshRemoteHistory() {
        val t = target ?: return
        if (ScaleTarget.current(this)?.scope != t.scope) return
        remoteHistory.text = "Lettura dal server…"
        scope.launch {
            val result = withContext(Dispatchers.IO) { MoscoRunServer(t.url, t.token).weighings() }
            if (ScaleTarget.current(this@ScaleActivity)?.scope != t.scope) {
                remoteHistory.text = "Configurazione cambiata."
                return@launch
            }
            if (result is ReadResult.Ok) serverReadings = result.value
            remoteHistory.text = when (result) {
                is ReadResult.Ok -> if (result.value.isEmpty()) "Nessuna pesata sul server negli ultimi 90 giorni."
                    else result.value.take(100).joinToString("\n\n", prefix = "Pesate archiviate dal server (ultime 100)\n") { e ->
                        String.format(Locale.ITALY, "%s · %.2f kg · %s · %s", e.measuredAt, e.weightKg,
                            e.impedanceOhm?.let { "$it Ω" } ?: "impedenza assente", e.attribution)
                    }
                is ReadResult.Failed -> "Storico non disponibile: ${result.message}"
            }
        }
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    override fun onStop() { stopScan(); clearReading(); super.onStop() }
}
