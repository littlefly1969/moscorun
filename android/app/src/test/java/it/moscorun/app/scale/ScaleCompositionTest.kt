package it.moscorun.app.scale

import org.junit.Assert.*
import org.junit.Test

class ScaleCompositionTest {
    @Test fun bmiIsArithmeticAndIndependentOfImpedance() {
        assertEquals(24.691358, ScaleComposition.bmi(80.0,180.0)!!, 0.000001)
        assertNull(ScaleComposition.bmi(80.0,0.0))
        assertNull(ScaleComposition.bmi(Double.NaN,180.0))
    }

    @Test fun publishedEquationPreservesMassBalanceAndRequiresOptIn() {
        val reading = ScaleReading(75.0,500)
        val estimate = ScaleComposition.experimentalFfm(reading,175.0,40,ScaleComposition.ModelSex.MALE,true)!!
        val expected = 13.055 + 0.204 * 75 + 0.394 * 175 * 175 / 500 - 0.136 * 40 + 8.125
        assertEquals(expected,estimate.fatFreeMassKg,1e-9)
        assertEquals(75.0,estimate.fatMassKg + estimate.fatFreeMassKg,1e-9)
        assertEquals(estimate.fatMassKg / 75.0 * 100,estimate.fatPercentage,1e-9)
        assertNull(ScaleComposition.experimentalFfm(reading,175.0,40,ScaleComposition.ModelSex.MALE,false))
    }

    @Test fun refusesMissingInputAndOutOfDomainResults() {
        val male = ScaleComposition.ModelSex.MALE
        assertNull(ScaleComposition.experimentalFfm(ScaleReading(75.0,null),175.0,40,male,true))
        assertNull(ScaleComposition.experimentalFfm(ScaleReading(75.0,500),175.0,76,male,true))
        assertNull(ScaleComposition.experimentalFfm(ScaleReading(75.0,1),175.0,40,male,true))
        assertNull(ScaleComposition.experimentalFfm(ScaleReading(25.0,500),175.0,40,male,true))
    }
}
