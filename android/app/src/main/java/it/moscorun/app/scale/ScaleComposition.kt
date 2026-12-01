package it.moscorun.app.scale

/** Research-only model, never a Xiaomi/provider measurement or an individually validated estimate. */
internal object ScaleComposition {
    const val MODEL = "Wu et al. 2015 / FFM equation 2"
    const val SOURCE_DOI = "10.1186/s12937-015-0041-0"
    const val COHORT_SEE_KG = 3.17

    enum class ModelSex(val coefficient: Int) { FEMALE(0), MALE(1) }

    data class Estimate(val fatFreeMassKg: Double, val fatMassKg: Double, val fatPercentage: Double)

    fun bmi(weightKg: Double, heightCm: Double): Double? {
        if (!weightKg.isFinite() || weightKg !in 2.0..300.0 ||
            !heightCm.isFinite() || heightCm !in 100.0..230.0) return null
        val metres = heightCm / 100.0
        return weightKg / (metres * metres)
    }

    /**
     * Wu et al., Nutr J 14:52 (2015), equation 2. Adult subset of the reported age/BMI range.
     * The study used standing foot-to-foot impedance at 50 kHz in healthy Taiwanese subjects.
     * The caller must explicitly enable exploratory transfer; device and population transfer are not validated.
     * No invented water, bone, muscle, visceral fat or manufacturer algorithm.
     */
    fun experimentalFfm(reading: ScaleReading, heightCm: Double, ageYears: Int, sex: ModelSex,
        exploratoryConsent: Boolean): Estimate? {
        if (!exploratoryConsent || ageYears !in 18..75) return null
        val bmi = bmi(reading.weightKg, heightCm) ?: return null
        if (bmi !in 15.8..43.1) return null
        val impedance = reading.impedanceOhm?.takeIf { it in 1..2999 } ?: return null
        val ffm = 13.055 + 0.204 * reading.weightKg + 0.394 * heightCm * heightCm / impedance -
            0.136 * ageYears + 8.125 * sex.coefficient
        if (!ffm.isFinite() || ffm <= 0.0 || ffm >= reading.weightKg) return null
        val fat = reading.weightKg - ffm
        return Estimate(ffm, fat, 100.0 * fat / reading.weightKg)
    }
}
