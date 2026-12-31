package io.github.lighteastds.purelook.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GyroOrientationCalculatorTest {

    private fun pack(x: Int, y: Int, z: Int): Int =
        ((x and 0x3FF) shl 20) or ((y and 0x3FF) shl 10) or (z and 0x3FF)

    @Test
    fun zeroReadingAndLockedModePreserveAngle() {
        val calc = GyroOrientationCalculator(smoothingAlpha = 1.0f)
        val a1 = calc.update(pack(0, 100, 100)) // 45 deg
        assertEquals(45f, a1, 1.0f)
        assertEquals(a1, calc.update(0), 0.01f)
        assertEquals(a1, calc.update(pack(0, 0, 100), locked = true), 0.01f)
    }

    @Test
    fun zeroZDoesNotProduceNaN() {
        val calc = GyroOrientationCalculator(smoothingAlpha = 1.0f)
        val angle = calc.update(pack(10, 200, 0))
        assertFalse(angle.isNaN())
        assertEquals(90f, angle, 1.0f)
    }

    @Test
    fun stillnessFilterFreezesAngleAfter20ConstantSamples() {
        val calc = GyroOrientationCalculator(smoothingAlpha = 1.0f)
        val steady = pack(10, 100, 100)
        var lastAngle = 0f
        repeat(25) {
            lastAngle = calc.update(steady)
        }
        assertTrue(calc.isStill)
        assertEquals(45f, lastAngle, 1.0f)
    }

    @Test
    fun shortestArcInterpolationWrapsCleanlyAcross360() {
        val mid = GyroOrientationCalculator.interpolateAngle(350f, 10f, 0.5f)
        assertEquals(0f, mid, 0.01f)

        val midBack = GyroOrientationCalculator.interpolateAngle(10f, 350f, 0.5f)
        assertEquals(0f, midBack, 0.01f)
    }

    @Test
    fun manualOffsetRotatesIn90DegreeSteps() {
        val calc = GyroOrientationCalculator(smoothingAlpha = 1.0f)
        assertEquals(90, calc.rotateOffset90())
        assertEquals(180, calc.rotateOffset90())
        assertEquals(270, calc.rotateOffset90())
        assertEquals(0, calc.rotateOffset90())
    }
}
