package com.sf12.telemetry1.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

class Telemetry1BrakingEstimatorTest {
    @Test
    fun offSwitchResidualIsNotDiscarded() {
        val points = listOf(
            point(0L, 200.0, brake = false, throttle = 0.0),
            point(270L, 190.0, brake = false, throttle = 0.0),
            point(540L, 180.0, brake = false, throttle = 0.0)
        )
        val result = Telemetry1BrakingEstimator().estimateLap(points, BrakeCalibration.fallback())

        assertFalse(result[1].brake)
        assertTrue("off-switch residual should survive the estimator", (result[1].residualDecelerationG ?: 0.0) > 0.05)
        assertTrue((result[1].brakingUtilisationPct ?: -1.0) in 0.0..100.0)
    }

    @Test
    fun fallbackCalibrationIsExplicitlyUncalibrated() {
        val calibration = Telemetry1BrakingEstimator().fitSessionCoastdown(emptyList())
        assertFalse(calibration.isCalibrated)
        assertTrue(calibration.coastSampleCount == 0)
    }

    @Test
    fun syntheticDownsampledSessionProducesFiniteValidationMetrics() {
        val generated = (0 until 3).map { lapIndex -> makeSyntheticLap(lapIndex) }
        val estimator = Telemetry1BrakingEstimator()
        val calibration = estimator.fitSessionCoastdown(generated.map { it.points })

        assertTrue("session calibration should find enough coast samples", calibration.isCalibrated)
        assertTrue(calibration.contributingLapCount >= 2)

        val estimated = generated.flatMap { lap ->
            estimator.estimateLap(lap.points, calibration).mapIndexed { index, point ->
                (point.brakingUtilisationPct ?: 0.0) to lap.truePedalPct[index]
            }
        }
        val estimateValues = estimated.map { it.first }
        val referenceValues = estimated.map { it.second }
        val rmse = sqrt(estimateValues.indices.sumOf { index ->
            val error = estimateValues[index] - referenceValues[index]
            error * error
        } / estimateValues.size)
        val correlation = pearson(estimateValues, referenceValues)

        // Synthetic regression metrics only; they do not establish real-car pedal accuracy.
        println(
            "Telemetry1 synthetic validation: RMSE=" + String.format("%.2f", rmse) +
                " percentage points, correlation=" + String.format("%.3f", correlation) +
                ", calibrationLaps=" + calibration.contributingLapCount +
                ", coastSamples=" + calibration.coastSampleCount
        )
        assertTrue(rmse.isFinite())
        assertTrue(correlation.isFinite())
        assertTrue("the synthetic profile should retain a positive relationship", correlation > 0.35)
        assertTrue(estimateValues.all { it.isFinite() && it in 0.0..100.0 })
    }

    private data class SyntheticLap(
        val points: List<TelemetryPoint>,
        val truePedalPct: List<Double>
    )

    private fun makeSyntheticLap(lapIndex: Int): SyntheticLap {
        val rawHz = 100
        val rawCount = rawHz * 60
        val speed = DoubleArray(rawCount)
        val pedal = DoubleArray(rawCount)
        val throttle = DoubleArray(rawCount)
        speed[0] = 87.0 - lapIndex * 3.5

        for (index in 0 until rawCount) {
            val t = index / rawHz.toDouble()
            pedal[index] = when {
                t in 8.0..13.0 -> (1.0 - 0.18 * (t - 8.0).pow(1.3)).coerceIn(0.0, 1.0)
                t in 24.0..27.5 -> 0.72 * cos((t - 24.0) / 3.5 * (PI / 2.0))
                t in 40.0..44.0 -> 0.95 * exp(-0.45 * (t - 40.0))
                else -> 0.0
            }
            throttle[index] = if (
                t in 2.0..13.2 || t in 18.0..27.8 || t in 34.0..44.2 || t in 51.0..54.0
            ) 0.0 else 100.0

            if (index > 0) {
                val v = speed[index - 1]
                val passive = 0.09 + 0.00016 * v * v
                val grip = 1.85 + 0.00040 * v * v
                val engineBrake = if (throttle[index] < 5.0) 0.055 + lapIndex * 0.008 else 0.0
                val regen = if (throttle[index] < 5.0) {
                    if (pedal[index] <= 0.05) 0.10 + 0.10 * (0.5 + 0.5 * sin(t * 1.7 + lapIndex))
                    else 0.035
                } else 0.0
                val engineAcceleration = (throttle[index] / 100.0) * max(0.2, 1.35 - 0.011 * v)
                val netG = engineAcceleration - passive - engineBrake - regen - pedal[index] * grip
                speed[index] = (v + netG * 9.81 / rawHz).coerceIn(18.0, 95.0)
            }
        }

        // 27 x 10 ms = 270 ms (~3.70 Hz); quantize speed to whole km/h.
        val sampledIndices = (0 until rawCount step 27).toList()
        val points = sampledIndices.map { index ->
            val t = index / rawHz.toDouble()
            val time = Instant.EPOCH.plusMillis(lapIndex * 100_000L + (t * 1000.0).toLong())
            TelemetryPoint(
                date = time,
                speed = kotlin.math.round(speed[index] * 3.6),
                rpm = 10_000,
                gear = 7,
                throttle = throttle[index],
                brake = pedal[index] > 0.05,
                drs = 0
            )
        }
        return SyntheticLap(points, sampledIndices.map { pedal[it] * 100.0 })
    }

    private fun point(timeMs: Long, speedKph: Double, brake: Boolean, throttle: Double) =
        TelemetryPoint(
            date = Instant.EPOCH.plusMillis(timeMs),
            speed = speedKph,
            rpm = 9_000,
            gear = 6,
            throttle = throttle,
            brake = brake,
            drs = 0
        )

    private fun pearson(a: List<Double>, b: List<Double>): Double {
        val meanA = a.average()
        val meanB = b.average()
        var numerator = 0.0
        var sumA = 0.0
        var sumB = 0.0
        for (index in a.indices) {
            val da = a[index] - meanA
            val db = b[index] - meanB
            numerator += da * db
            sumA += da * da
            sumB += db * db
        }
        val denominator = sqrt(sumA * sumB)
        return if (denominator <= 1e-12) 0.0 else numerator / denominator
    }
}
