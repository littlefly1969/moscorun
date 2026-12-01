package it.moscorun.app.ble.omron

import android.app.AlertDialog
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import it.moscorun.app.AppGraph
import it.moscorun.app.server.ReadResult
import it.moscorun.app.server.WorkoutFormat
import it.moscorun.app.ui.Palette
import it.moscorun.app.ui.SeriesChartView
import it.moscorun.app.ui.action
import it.moscorun.app.ui.card
import it.moscorun.app.ui.column
import it.moscorun.app.ui.dp
import it.moscorun.app.ui.heading
import it.moscorun.app.ui.label
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/** Device setup, explicit historic attribution, private queue and actual server history. */
@RequiresApi(31)
class OmronActivity : ComponentActivity() {
    private val scope = MainScope()
    private val coordinator by lazy { OmronCoordinator(this) }
    private var state = OmronCoordinator.State(null, emptyList(), false)
    private var status = ""
    private var busy = false
    private var candidates = emptyList<OmronCoordinator.Candidate>()
    private var reviewLimit = 25
    private var localLimit = 25
    private var remote = emptyList<OmronWire.RemoteReading>()
    private var remoteAsOf: String? = null
    private var moreRemote = false
    private var remoteLoaded = false
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        status = if (OmronCoordinator.hasPermissions(this)) "Permessi concessi." else "Permessi Bluetooth mancanti."
        refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT < 31) {
            finish()
            return
        }
        refresh()
    }

    override fun onResume() {
        super.onResume()
        if (!busy && Build.VERSION.SDK_INT >= 31) refresh()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun refresh() = scope.launch {
        state = withContext(Dispatchers.IO) { coordinator.state() }
        if (status.isBlank()) status = withContext(Dispatchers.IO) { coordinator.lastStatus().orEmpty() }
        if (!isDestroyed) draw()
    }

    private fun perform(operation: suspend () -> String) {
        if (busy) return
        busy = true
        draw()
        scope.launch {
            status = try { withContext(Dispatchers.IO) { operation() } }
                catch (e: CancellationException) {
                    if (e is kotlinx.coroutines.TimeoutCancellationException) "Operazione OMRON scaduta." else throw e
                } catch (_: Exception) { "Operazione OMRON non completata. Verificare configurazione e connessione." }
                finally { busy = false }
            withContext(Dispatchers.IO) { runCatching { OmronBackground.schedule(this@OmronActivity) } }
            refresh()
        }
    }

    private fun draw() {
        if (isDestroyed) return
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            addView(column().apply {
                setPadding(dp(18), dp(20), dp(18), dp(24))
                setBackgroundColor(Palette.background)
                setOnApplyWindowInsetsListener { view, insets ->
                    @Suppress("DEPRECATION")
                    view.setPadding(dp(18) + insets.systemWindowInsetLeft, dp(20) + insets.systemWindowInsetTop,
                        dp(18) + insets.systemWindowInsetRight, dp(24) + insets.systemWindowInsetBottom)
                    insets
                }
                heading("Dispositivi Bluetooth", "Pressione OMRON")
                label("HEM-7322T-E · acquisizione diretta senza OMRON connect", 14f, color = Palette.muted)
                if (busy) label("Operazione in corso…", 14f, color = Palette.muted)
                if (status.isNotBlank()) label(status, 13f)
                if (!state.configured) {
                    label("Configurare prima il server MoscoRun.", color = Palette.warning)
                } else {
                    profileCard()
                    localCard()
                    historyCard()
                }
                action("Indietro") { finish() }
            })
        })
    }

    private fun LinearLayout.profileCard() = card {
        val p = state.profile
        label("Assegnazione", 17f, bold = true)
        label("Il profilo selezionato sul misuratore non identifica biometricamente la persona.", 13f, color = Palette.muted)
        if (!OmronCoordinator.hasPermissions(this@OmronActivity)) {
            action("Concedi permessi Bluetooth", enabled = !busy) { permissions.launch(OmronCoordinator.permissions) }
        }
        if (p == null) {
            action("Cerca HEM-7322T-E", enabled = !busy && OmronCoordinator.hasPermissions(this@OmronActivity)) {
                perform {
                    candidates = coordinator.discover()
                    if (candidates.isEmpty()) "Nessun OMRON rilevato. Attivare Bluetooth sul misuratore."
                    else "${candidates.size} dispositivi rilevati. Selezionare il proprio."
                }
            }
            candidates.forEach { candidate ->
                action(candidate.name + " · " + candidate.address, enabled = !busy) { configure(candidate) }
            }
            return@card
        }
        label("Profilo ${p.userSlot} · ${if (p.exclusive) "uso esclusivo" else "uso condiviso"} · ${p.zone}")
        label(if (p.revoked) "Revoca in attesa o assegnazione non più valida."
            else if (p.confirmedAt == null) "Associazione non completata."
            else if (!p.baselineDone) "Prima lettura: tutto lo storico sarà da verificare."
            else "Storico iniziale acquisito; le nuove misure seguono la policy del profilo.", 13f, color = Palette.muted)
        if (p.revoked) {
            action("Completa revoca", enabled = !busy) { perform { coordinator.revoke() } }
        } else if (p.confirmedAt == null) {
            action(if (p.paired) "Completa registrazione server" else "Associa in modalità -P-", enabled = !busy) {
                confirmPair(p.paired)
            }
        } else {
            action("Leggi memoria OMRON", enabled = !busy) { perform { coordinator.sync(read = true, background = false).message } }
            action("Sincronizza coda", enabled = !busy) { perform { coordinator.sync(read = false, background = false).message } }
            action(if (p.automatic) "Disattiva acquisizione automatica" else "Attiva acquisizione automatica", enabled = !busy) {
                if (p.automatic) perform { coordinator.setAutomatic(false); "Acquisizione automatica disattivata." }
                else AlertDialog.Builder(this@OmronActivity).setTitle("Acquisizione automatica")
                    .setMessage("MoscoRun proverà a leggere il profilo selezionato quando il misuratore si annuncia. Android può ritardare la connessione; lo storico resta recuperabile manualmente. Le misure da verificare non sono inviate.")
                    .setPositiveButton("Attiva") { _, _ -> perform { coordinator.setAutomatic(true); "Acquisizione automatica attivata." } }
                    .setNegativeButton("Annulla", null).show()
            }
        }
        action("Revoca assegnazione", enabled = !busy) {
            AlertDialog.Builder(this@OmronActivity).setTitle("Revocare il profilo?")
                .setMessage("L'acquisizione si ferma. La coda locale non inviata verrà eliminata dopo la conferma del server. I dati già archiviati restano al precedente account.")
                .setPositiveButton("Revoca") { _, _ -> perform { coordinator.revoke() } }
                .setNegativeButton("Annulla", null).show()
        }
    }

    private fun configure(candidate: OmronCoordinator.Candidate) {
        val fields = column()
        val firstId = android.view.View.generateViewId()
        val secondId = android.view.View.generateViewId()
        val users = RadioGroup(this).apply {
            addView(RadioButton(context).apply { id = firstId; text = "Profilo 1" })
            addView(RadioButton(context).apply { id = secondId; text = "Profilo 2" })
        }
        fields.addView(users)
        val exclusive = CheckBox(this).apply { text = "Questo profilo sarà utilizzato esclusivamente da me" }
        fields.addView(exclusive)
        val zone = EditText(this).apply { hint = "Fuso dell'orologio OMRON (es. Europe/Rome)"; setText(ZoneId.systemDefault().id) }
        fields.addView(zone)
        val verified = CheckBox(this).apply { text = "Ho verificato modello HEM-7322T-E, profilo, data, ora e fuso del dispositivo" }
        fields.addView(verified)
        val dialog = AlertDialog.Builder(this).setTitle("Assegna il tuo profilo").setView(fields)
            .setMessage("Lo storico precedente non verrà attribuito automaticamente. Se il profilo è condiviso, ogni misura richiederà conferma.")
            .setPositiveButton("Salva", null).setNegativeButton("Annulla", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (!verified.isChecked || users.checkedRadioButtonId !in setOf(firstId, secondId)) {
                    verified.error = "Confermare modello, profilo e orologio."
                    return@setOnClickListener
                }
                val zoneId = zone.text.toString().trim()
                if (runCatching { ZoneId.of(zoneId) }.isFailure) {
                    zone.error = "Fuso non valido"
                    return@setOnClickListener
                }
                val slot = if (users.checkedRadioButtonId == firstId) 1 else 2
                val isExclusive = exclusive.isChecked
                dialog.dismiss()
                perform {
                    coordinator.createDraft(candidate.address, slot, zoneId, isExclusive)
                    "Bozza salvata. Avviare il pairing fisico."
                }
            }
        }
        dialog.show()
    }

    private fun confirmPair(alreadyPaired: Boolean) {
        if (alreadyPaired) {
            perform { coordinator.pairAndBind() }
            return
        }
        AlertDialog.Builder(this).setTitle("Pairing OMRON")
            .setMessage("Tenere premuto il pulsante Bluetooth fino al simbolo -P-. La nuova chiave di associazione può sostituire quella di altri telefoni. Nessuna modifica alle misure o alla calibrazione. Procedere solo con il proprio misuratore e il consenso degli altri utilizzatori.")
            .setPositiveButton("Associa") { _, _ -> perform { coordinator.pairAndBind() } }
            .setNegativeButton("Annulla", null).show()
    }

    private fun LinearLayout.localCard() = card {
        val p = state.profile ?: return@card
        label("Coda privata del telefono", 17f, bold = true)
        val records = state.records
        val review = records.filter { it.status == LocalOmronStatus.REVIEW }
        label("${review.size} da verificare · ${records.count { it.status == LocalOmronStatus.PENDING }} in attesa di invio · ${records.count { it.status == LocalOmronStatus.SYNCED }} confermate dal server", 13f)
        if (review.isNotEmpty()) label("Confermare soltanto le misure che riconosci come tue.", 13f, color = Palette.warning)
        review.take(reviewLimit).forEach { record ->
            recordLabel(record)
            action("Conferma che è mia", enabled = !busy && !p.revoked) { confirmRecord(record, p) }
            action("Escludi", enabled = !busy) { confirmExclude(record) }
        }
        if (review.size > reviewLimit) action("Altre misure da verificare") { reviewLimit += 25; draw() }
        val others = records.filter { it.status != LocalOmronStatus.REVIEW }
        others.take(localLimit).forEach { record ->
            recordLabel(record)
            label(when (record.status) {
                LocalOmronStatus.PENDING -> "In coda"
                LocalOmronStatus.SYNCED -> "Confermata dal server"
                LocalOmronStatus.EXCLUDED -> "Esclusa"
                LocalOmronStatus.INVALID -> "Record o orologio non valido"
                LocalOmronStatus.BLOCKED -> "Rifiutata dal server"
                else -> "Da verificare"
            }, 12f, color = Palette.muted)
            if (record.status in setOf(LocalOmronStatus.PENDING, LocalOmronStatus.INVALID, LocalOmronStatus.BLOCKED))
                action("Escludi", enabled = !busy) { confirmExclude(record) }
        }
        if (others.size > localLimit) action("Altre misure locali") { localLimit += 25; draw() }
    }

    private fun LinearLayout.recordLabel(r: LocalOmronRecord) {
        label("${r.localTime ?: "Data non valida"} · ${r.systolic ?: "—"}/${r.diastolic ?: "—"} mmHg · ${r.pulse ?: "—"} bpm")
        if (r.movement || r.irregular) label(listOfNotNull("Movimento".takeIf { r.movement },
            "Battito irregolare".takeIf { r.irregular }).joinToString(" · "), 12f, color = Palette.warning)
        r.detail?.let { label(it, 12f, color = Palette.muted) }
    }

    private fun confirmRecord(r: LocalOmronRecord, p: LocalOmronProfile) {
        val local = LocalDateTime.parse(requireNotNull(r.localTime))
        val offsets = ZoneId.of(p.zone).rules.getValidOffsets(local)
        if (offsets.size > 1) {
            AlertDialog.Builder(this).setTitle("Orario ambiguo: seleziona l'offset reale")
                .setItems(offsets.map(ZoneOffset::toString).toTypedArray()) { _, index -> approve(r, offsets[index]) }
                .setNegativeButton("Annulla", null).show()
        } else approve(r, offsets.singleOrNull())
    }

    private fun approve(r: LocalOmronRecord, offset: ZoneOffset?) {
        AlertDialog.Builder(this).setTitle("Conferma attribuzione")
            .setMessage("Confermi che la misura ${r.localTime}, ${r.systolic}/${r.diastolic} mmHg è stata effettuata da te?")
            .setPositiveButton("Confermo") { _, _ ->
                perform { coordinator.approve(r.key, offset); coordinator.sync(read = false, background = false).message }
            }.setNegativeButton("Annulla", null).show()
    }

    private fun confirmExclude(r: LocalOmronRecord) {
        AlertDialog.Builder(this).setTitle("Escludere questa misura?")
            .setMessage("Non verrà inviata o attribuita automaticamente in futuro.")
            .setPositiveButton("Escludi") { _, _ -> perform { coordinator.exclude(r.key); "Misura esclusa." } }
            .setNegativeButton("Annulla", null).show()
    }

    private fun LinearLayout.historyCard() = card {
        label("Archivio sul server", 17f, bold = true)
        action(if (remoteLoaded) "Aggiorna storico" else "Leggi storico", enabled = !busy) { loadHistory(false) }
        if (remoteLoaded && remote.isEmpty()) label("Nessuna misura confermata sul server.", 13f, color = Palette.muted)
        val sorted = remote.sortedBy { OffsetDateTime.parse(it.measuredAt).toInstant() }
        if (sorted.size >= 2) {
            val times = sorted.map { OffsetDateTime.parse(it.measuredAt).toInstant().toEpochMilli() }.toLongArray()
            label("Sistolica (mmHg)", 13f)
            addView(SeriesChartView(context, times, sorted.map { it.systolic.toDouble() }.toDoubleArray()),
                LinearLayout.LayoutParams(-1, dp(145)))
            label("Diastolica (mmHg)", 13f)
            addView(SeriesChartView(context, times, sorted.map { it.diastolic.toDouble() }.toDoubleArray()),
                LinearLayout.LayoutParams(-1, dp(145)))
        }
        remote.forEach { item ->
            label("${WorkoutFormat.dateTime(item.measuredAt)} · ${item.systolic}/${item.diastolic} mmHg · ${item.pulse} bpm")
            label(OmronWire.phaseLabel(item.phase), 12f, color = Palette.muted)
        }
        if (moreRemote) action("Altre misure dal server", enabled = !busy) { loadHistory(true) }
    }

    private fun loadHistory(next: Boolean) {
        perform {
            val server = AppGraph.of(this).server() ?: return@perform "Server non configurato."
            val last = if (next) remote.lastOrNull() else null
            when (val result = server.omronReadingPage(if (next) remoteAsOf else null, last?.measuredAt, last?.id)) {
                is ReadResult.Failed -> result.message
                is ReadResult.Ok -> {
                    val page = result.value
                    remote = if (next) remote + page.items else page.items
                    remoteAsOf = page.asOf
                    moreRemote = page.hasMore
                    remoteLoaded = true
                    "${remote.size} misure lette dal server."
                }
            }
        }
    }
}
