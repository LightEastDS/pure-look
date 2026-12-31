package io.github.lighteastds.purelook.protocol

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.sqrt

/**
 * Decodes 30-bit packed 3-axis accelerometer readings (10 bits each for X, Y, Z),
 * applies a 20-sample standard-deviation stillness filter to prevent micro-jitter,
 * and computes a smoothly interpolated rotation angle in degrees.
 */
class GyroOrientationCalculator(
    private val smoothingAlpha: Float = 0.25f,
    private val stillnessThreshold: Double = 3.0
) {
    private val windowSize = 20
    private val dataX = LongArray(windowSize)
    private val dataY = LongArray(windowSize)
    private val dataZ = LongArray(windowSize)
    private var sampleIndex = 0
    private var sampleCount = 0

    var lastRawX: Int = 0
        private set
    var lastRawY: Int = 0
        private set
    var lastRawZ: Int = 0
        private set
    var isStill: Boolean = false
        private set
    var currentAngleDeg: Float = 0f
        private set
    var manualOffsetDeg: Int = 0
        set(value) {
            field = ((value % 360) + 360) % 360
        }

    fun reset() {
        dataX.fill(0L)
        dataY.fill(0L)
        dataZ.fill(0L)
        sampleIndex = 0
        sampleCount = 0
        isStill = false
        currentAngleDeg = 0f
    }

    /**
     * Feed a new packed 30-bit accelerometer reading and return the effective display rotation angle
     * (smoothed sensor angle + manual 90-degree calibration offset).
     */
    fun update(raw: Int, locked: Boolean = false): Float {
        if (raw == 0 || locked) {
            return effectiveAngle()
        }

        val regX = (raw ushr 20) and 0x3FF
        val regY = (raw ushr 10) and 0x3FF
        val regZ = raw and 0x3FF
        lastRawX = regX
        lastRawY = regY
        lastRawZ = regZ

        val x = if (regX >= 512) (1024 - regX).toLong() else regX.toLong()
        val y = if (regY >= 512) (1024 - regY).toLong() else regY.toLong()
        val z = if (regZ >= 512) (1024 - regZ).toLong() else regZ.toLong()

        var rad = if (z == 0L) PI / 2.0 else atan(y.toDouble() / z.toDouble())
        if (regZ > 512) {
            rad = PI - rad
        }
        if (regY > 512) {
            rad = 2.0 * PI - rad
        }

        dataX[sampleIndex] = x
        dataY[sampleIndex] = y
        dataZ[sampleIndex] = z
        sampleIndex = (sampleIndex + 1) % windowSize
        if (sampleCount < windowSize) sampleCount++

        if (sampleCount >= windowSize) {
            val stdX = stdDev(dataX)
            val stdY = stdDev(dataY)
            val stdZ = stdDev(dataZ)
            isStill = stdX <= stillnessThreshold && stdY <= stillnessThreshold && stdZ <= stillnessThreshold
            if (isStill) {
                return effectiveAngle()
            }
        }

        val targetDeg = if (abs(rad) > 0.01) {
            normalizeDeg((rad * 180.0 / PI).toFloat())
        } else {
            0f
        }

        currentAngleDeg = if (sampleCount <= 1) {
            targetDeg
        } else {
            interpolateAngle(currentAngleDeg, targetDeg, smoothingAlpha)
        }
        return effectiveAngle()
    }

    fun effectiveAngle(): Float = normalizeDeg(currentAngleDeg + manualOffsetDeg)

    fun rotateOffset90(): Int {
        manualOffsetDeg = (manualOffsetDeg + 90) % 360
        return manualOffsetDeg
    }

    companion object {
        fun normalizeDeg(deg: Float): Float {
            var d = deg % 360f
            if (d < 0f) d += 360f
            return d
        }

        fun interpolateAngle(current: Float, target: Float, alpha: Float): Float {
            var delta = (target - current) % 360f
            if (delta > 180f) delta -= 360f
            if (delta < -180f) delta += 360f
            return normalizeDeg(current + delta * alpha)
        }

        internal fun stdDev(values: LongArray): Double {
            if (values.isEmpty()) return 0.0
            var sum = 0.0
            for (v in values) sum += v.toDouble()
            val mean = sum / values.size
            var variance = 0.0
            for (v in values) {
                val diff = v.toDouble() - mean
                variance += diff * diff
            }
            return sqrt(variance / values.size)
        }
    }
}
