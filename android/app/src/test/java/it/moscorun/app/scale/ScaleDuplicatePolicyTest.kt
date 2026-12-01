package it.moscorun.app.scale

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class ScaleDuplicatePolicyTest {
    private val now = Instant.parse("2026-12-01T10:00:00Z")
    private val reading = ScaleReading(75.0,480)

    @Test fun flagsPossibleReplayButNotClearlyDifferentMeasurements() {
        assertTrue(ScaleDuplicatePolicy.possibleReplay(reading,now,ScaleReading(75.05,480),now.plusSeconds(60)))
        assertTrue(ScaleDuplicatePolicy.possibleReplay(reading,now,ScaleReading(75.0,null),now.plusSeconds(60)))
        assertFalse(ScaleDuplicatePolicy.possibleReplay(reading,now,reading,now.plusSeconds(181)))
        assertFalse(ScaleDuplicatePolicy.possibleReplay(reading,now,ScaleReading(75.2,480),now.plusSeconds(60)))
        assertFalse(ScaleDuplicatePolicy.possibleReplay(reading,now,ScaleReading(75.0,510),now.plusSeconds(60)))
    }
}
