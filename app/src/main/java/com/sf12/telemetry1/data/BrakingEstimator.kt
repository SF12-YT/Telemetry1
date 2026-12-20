package com.sf12.telemetry1.data

import kotlin.math.abs
import kotlin.math.max

data class BrakeCalibration(
    val c0: Double,
    val c2: Double,
    val coastSampleCount: Int,
    val contributingLapCount: Int,
    val isCalibrated: Boolean
) {
    companion object {
        fun fallback() = BrakeCalibration(
            c0 = 0.08,
            c2 = 0.00014,
            coastSampleCount = 0,
            contributingLapCount = 0,
            isCalibrated = false
        )
    }
}

/**
 * Derives residual longitudinal deceleration and a braking-utilisation proxy.
 * Neither output is measured hydraulic pressure or pedal travel.
 *
 * Residual deceleration can include engine braking, MGU-K regeneration and
 * hydraulic braking. Utilisation divides that residual by an assumed
 * speed-dependent grip envelope; it is not actual pedal percentage.
 */
class Telemetry1BrakingEstimator(
    private val quantile: Double = 0.15,
    private val minimumCoastSamples: Int = 25,
    private val maximumDerivativeGapSeconds: Double = 1.25,
    private val gripBaseG: Double = 1.85,
    private val aeroGripK: Double = 0.00040
) {
    init {
        require(quantile in 0.05..0.45)
        require(minimumCoastSamples >= 5)
        require(maximumDerivativeGapSeconds > 0.0)
        require(gripBaseG > 0.0)
        require(aeroGripK >= 0.0)
    }

    fun fitSessionCoastdown(sessionLaps: List<List<TelemetryPoint>>): BrakeCalibration {
        val speeds = ArrayList<Double>()
        val decelerations = ArrayList<Double>()
        var contributingLaps = 0

        sessionLaps.forEach { lap ->
            if (lap.size < 3) return@forEach
            val decel = computeDecelerationG(lap)
            var contributed = false

            lap.forEachIndexed { index, point ->
                val speedMs = point.speed.coerceAtLeast(0.0) / 3.6
                val value = decel[index]
                val coastSample = !point.brake &&
                    point.throttle <= 3.0 &&
                    speedMs >= 5.0 &&
                    value > 0.05 &&
                    value < 2.2

                if (coastSample) {
                    speeds += speedMs
                    decelerations += value
                    contributed = true
                }
            }
            if (contributed) contributingLaps++
        }

        if (speeds.size < minimumCoastSamples) return BrakeCalibration.fallback()
        val speedSpan = (speeds.maxOrNull() ?: 0.0) - (speeds.minOrNull() ?: 0.0)
        // c0 and c2 cannot be separated reliably when coast samples cover
        // only a narrow speed band. Prefer an explicit fallback to false precision.
        if (speedSpan < 10.0) return BrakeCalibration.fallback()

        val fitted = fitLowerQuantile(speeds, decelerations) ?: return BrakeCalibration.fallback()
        return BrakeCalibration(
            c0 = fitted.first,
            c2 = fitted.second,
            coastSampleCount = speeds.size,
            contributingLapCount = contributingLaps,
            isCalibrated = true
        )
    }

    fun estimateLap(
        points: List<TelemetryPoint>,
        calibration: BrakeCalibration
    ): List<TelemetryPoint> {
        if (points.isEmpty()) return points
        val deceleration = computeDecelerationG(points)

        return points.mapIndexed { index, point ->
            val speedMs = point.speed.coerceAtLeast(0.0) / 3.6
            val passiveBaseline = calibration.c0 + calibration.c2 * speedMs * speedMs
            val residual = max(0.0, deceleration[index] - passiveBaseline)
            // A small noise floor applies only when the raw switch is off.
            // Larger off-switch residuals (e.g. harvesting) are retained.
            val retainedResidual = if (!point.brake && residual < 0.05) 0.0 else residual
            val gripEnvelope = max(0.1, gripBaseG + aeroGripK * speedMs * speedMs)
            val utilisation = (retainedResidual / gripEnvelope * 100.0).coerceIn(0.0, 100.0)

            point.copy(
                residualDecelerationG = retainedResidual,
                brakingUtilisationPct = utilisation
            )
        }
    }

    /**
     * Adjacent-sample finite differences preserve native sampling detail.
     * Each raw slope spans one sample interval; neighbouring slopes are
     * averaged at the sample. No long, fixed-width smoother is applied.
     */
    private fun computeDecelerationG(points: List<TelemetryPoint>): DoubleArray {
        val count = points.size
        if (count < 2) return DoubleArray(count)

        val segmentSlopes = DoubleArray(count - 1) { Double.NaN }
        for (index in 0 until count - 1) {
            val start = points[index]
            val end = points[index + 1]
            val dt = (end.date.toEpochMilli() - start.date.toEpochMilli()) / 1000.0
            if (dt <= 0.0 || dt > maximumDerivativeGapSeconds) continue

            val startSpeed = start.speed / 3.6
            val endSpeed = end.speed / 3.6
            segmentSlopes[index] = -(endSpeed - startSpeed) / dt / 9.81
        }

        return DoubleArray(count) { index ->
            val left = if (index > 0) segmentSlopes[index - 1] else Double.NaN
            val right = if (index < segmentSlopes.size) segmentSlopes[index] else Double.NaN
            when {
                left.isFinite() && right.isFinite() -> (left + right) / 2.0
                left.isFinite() -> left
                right.isFinite() -> right
                else -> 0.0
            }
        }
    }

    /**
     * IRLS approximation to asymmetric quantile regression:
     * G_passive(v) = c0 + c2 * v^2. Speed is scaled by 90 m/s for conditioning.
     */
    private fun fitLowerQuantile(
        speedMs: List<Double>,
        decelerationG: List<Double>
    ): Pair<Double, Double>? {
        if (speedMs.size != decelerationG.size || speedMs.size < minimumCoastSamples) return null

        val x = DoubleArray(speedMs.size) { index ->
            val normalized = speedMs[index] / 90.0
            normalized * normalized
        }
        val y = decelerationG.toDoubleArray()
        var c0 = 0.08
        var scaledC2 = 0.00014 * 90.0 * 90.0
        val huberScale = 0.08

        repeat(60) {
            var s00 = 0.0
            var s01 = 0.0
            var s11 = 0.0
            var s0y = 0.0
            var s1y = 0.0

            for (index in x.indices) {
                val residual = y[index] - (c0 + scaledC2 * x[index])
                val asymmetricWeight = if (residual >= 0.0) quantile else (1.0 - quantile)
                val robustWeight = if (abs(residual) > huberScale) huberScale / abs(residual) else 1.0
                val weight = asymmetricWeight * robustWeight
                s00 += weight
                s01 += weight * x[index]
                s11 += weight * x[index] * x[index]
                s0y += weight * y[index]
                s1y += weight * x[index] * y[index]
            }

            val determinant = s00 * s11 - s01 * s01
            if (abs(determinant) < 1e-12) return null

            val nextC0 = ((s0y * s11) - (s1y * s01)) / determinant
            val nextScaledC2 = ((s1y * s00) - (s0y * s01)) / determinant
            val boundedC0 = nextC0.coerceIn(0.02, 0.35)
            val boundedScaledC2 = nextScaledC2.coerceIn(0.00005 * 8100.0, 0.00040 * 8100.0)
            val delta = max(abs(boundedC0 - c0), abs(boundedScaledC2 - scaledC2))
            c0 = boundedC0
            scaledC2 = boundedScaledC2
            if (delta < 1e-8) return c0 to (scaledC2 / 8100.0)
        }

        if (!c0.isFinite() || !scaledC2.isFinite()) return null
        return c0 to (scaledC2 / 8100.0)
    }
}
