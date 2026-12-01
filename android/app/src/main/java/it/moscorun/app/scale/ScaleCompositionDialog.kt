package it.moscorun.app.scale

import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale

/** Explicit exploration of a confirmed measurement. Profile inputs are transient and never uploaded. */
internal fun showScaleComposition(context: Context, event: ScaleEvent) {
    val panel = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val p = (16 * resources.displayMetrics.density).toInt()
        setPadding(p, p, p, p)
    }
    fun text(value: String) = TextView(context).apply { text = value; panel.addView(this) }
    fun field(hintText: String, kind: Int) = EditText(context).apply {
        hint = hintText; inputType = kind; setSingleLine(); panel.addView(this)
    }
    text("Pesata del ${event.measuredAt}: ${event.reading.weightKg} kg · ${event.reading.impedanceOhm?.let { "$it Ω" } ?: "impedenza assente"}")
    val height = field("Altezza al momento della pesata (cm)", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
    val age = field("Età al momento della pesata (anni)", InputType.TYPE_CLASS_NUMBER)
    text("Variabile sesso usata nell'equazione pubblicata (solo per stima sperimentale):")
    val sex = RadioGroup(context).apply { orientation = RadioGroup.VERTICAL; panel.addView(this) }
    val female = RadioButton(context).apply { id = android.view.View.generateViewId(); text = "Femmina (codice 0)" }
    val male = RadioButton(context).apply { id = android.view.View.generateViewId(); text = "Maschio (codice 1)" }
    sex.addView(female); sex.addView(male)
    text("BMI: calcolo aritmetico. FFM e grasso: modello di ricerca Wu 2015, non validato sulla Xiaomi o sul singolo atleta. Studio piede-piede a 50 kHz, popolazione taiwanese sana. Non usare per decisioni cliniche o obiettivi alimentari.")
    val consent = CheckBox(context).apply {
        text = "Voglio esplorare la stima non validata, senza inserirla nell'archivio scientifico."
        panel.addView(this)
    }
    val result = text("")
    val dialog = AlertDialog.Builder(context).setTitle("Analisi della pesata")
        .setView(ScrollView(context).apply { addView(panel) })
        .setPositiveButton("Calcola", null).setNegativeButton("Chiudi", null).create()
    dialog.setOnShowListener {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val cm = height.text.toString().replace(',', '.').toDoubleOrNull()
            val bmi = cm?.let { ScaleComposition.bmi(event.reading.weightKg, it) }
            if (bmi == null || cm == null) {
                result.text = "Inserisci un'altezza valida in cm."
                return@setOnClickListener
            }
            val modelSex = when (sex.checkedRadioButtonId) {
                female.id -> ScaleComposition.ModelSex.FEMALE
                male.id -> ScaleComposition.ModelSex.MALE
                else -> null
            }
            val years = age.text.toString().toIntOrNull()
            val estimate = if (modelSex != null && years != null)
                ScaleComposition.experimentalFfm(event.reading, cm, years, modelSex, consent.isChecked) else null
            result.text = buildString {
                append(String.format(Locale.ITALY, "BMI (calcolato): %.2f kg/m²", bmi))
                if (estimate != null) {
                    append(String.format(Locale.ITALY, "\n\nStime sperimentali:\nMassa priva di grasso %.1f kg\nMassa grassa %.1f kg (%.1f%%)",
                        estimate.fatFreeMassKg, estimate.fatMassKg, estimate.fatPercentage))
                    append("\nErrore standard nella coorte originale: 3,17 kg FFM. Non è un intervallo personale. Validità sulla Xiaomi ignota.")
                    append("\nMetodo: ${ScaleComposition.MODEL}; DOI ${ScaleComposition.SOURCE_DOI}.")
                } else append("\n\nStima BIA non disponibile: richiede impedenza, età adulta nel dominio, variabile sesso e consenso esplicito.")
                append("\n\nAcqua, muscoli, ossa, grasso viscerale e altre metriche non sono misurati dal pacchetto BLE. Nessun valore inventato.")
            }
        }
    }
    dialog.show()
}
