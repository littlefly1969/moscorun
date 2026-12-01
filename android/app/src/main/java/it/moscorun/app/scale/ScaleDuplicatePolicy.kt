package it.moscorun.app.scale

import java.time.Duration
import java.time.Instant
import kotlin.math.abs

/** Similar readings are candidates for review, not proof of identity. Never silently erase a second weighing. */
internal object ScaleDuplicatePolicy {
    fun possibleReplay(first: ScaleReading, firstAt: Instant, second: ScaleReading, secondAt: Instant): Boolean {
        if (Duration.between(firstAt, secondAt).abs() > Duration.ofMinutes(3)) return false
        if (!first.weightKg.isFinite() || !second.weightKg.isFinite() ||
            abs(first.weightKg - second.weightKg) > 0.051) return false
        return first.impedanceOhm == null || second.impedanceOhm == null || first.impedanceOhm == second.impedanceOhm
    }
}
