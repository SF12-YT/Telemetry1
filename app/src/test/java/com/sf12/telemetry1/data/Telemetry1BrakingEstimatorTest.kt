package com.sf12.telemetry1.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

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
        assertTrue((result[1].brakingConfidencePct ?: -1.0) in 0.0..100.0)
    }

    @Test
    fun archiveLongitudinalAccelerationContributesToEstimate() {
        val points = listOf(
            point(0L, 180.0, brake = false, throttle = 0.0, accelerationX = -19.6133),
            point(270L, 180.0, brake = false, throttle = 0.0, accelerationX = -19.6133),
            point(540L, 180.0, brake = false, throttle = 0.0, accelerationX = -9.80665)
        )
        val result = Telemetry1BrakingEstimator().estimateLap(points, BrakeCalibration.fallback())

        assertTrue(
            "smoothed archive longitudinal acceleration should contribute even when rounded speed is flat",
            (result[1].residualDecelerationG ?: 0.0) > 0.5
        )
        assertNotNull(result[1].brakingConfidencePct)
    }

    @Test
    fun lateralLoadReducesAvailableLongitudinalGrip() {
        val lowLateral = listOf(
            point(0L, 180.0, false, 0.0, accelerationX = -9.0, accelerationY = 0.0),
            point(270L, 170.0, false, 0.0, accelerationX = -9.0, accelerationY = 0.0)
        )
        val highLateral = lowLateral.map { it.copy(accelerationY = 20.0) }
        val estimator = Telemetry1BrakingEstimator()

        val low = estimator.estimateLap(lowLateral, BrakeCalibration.fallback())[0].brakingUtilisationPct ?: 0.0
        val high = estimator.estimateLap(highLateral, BrakeCalibration.fallback())[0].brakingUtilisationPct ?: 0.0

        assertTrue("cornering load should reduce the available longitudinal grip estimate", high > low)
    }

    @Test
    fun sessionCalibrationFitsSpeedRpmGearAndDrsFeatures() {
        val laps = (0..2).map { lapIndex ->
            buildLiftOffLap(lapIndex)
        }
        val calibration = Telemetry1BrakingEstimator().fitSessionCoastdown(laps)

        assertTrue("multi-signal lift-off calibration should succeed", calibration.isCalibrated)
        assertTrue(calibration.coastSampleCount >= 30)
        assertTrue(calibration.contributingLapCount >= 2)
        assertTrue(calibration.c0.isFinite())
        assertTrue(calibration.c2.isFinite())
        assertTrue(calibration.rpmCoefficientG.isFinite())
        assertTrue(calibration.gearCoefficientG.isFinite())
        assertTrue(calibration.drsCoefficientG.isFinite())
    }

    @Test
    fun rtsSessionCalibrationUsesSpeedOnlyDynamics() {
        val laps = (0..2).map { lapIndex -> buildLiftOffLap(lapIndex) }
        val calibration = Telemetry1BrakingEstimator().fitSessionCoastdownRts(laps)

        assertTrue("RTS coastdown calibration should succeed", calibration.isCalibrated)
        assertTrue(calibration.coastSampleCount >= 30)
        assertTrue(calibration.c0.isFinite() && calibration.c2.isFinite())
    }

    @Test
    fun rtsLapEstimateProvidesFiniteContributionUncertainty() {
        val points = (0..20).map { index ->
            val timeMs = index * 270L
            val speedMs = 80.0 - index * 0.75
            point(
                timeMs = timeMs,
                speedKph = speedMs * 3.6,
                brake = index in 3..15,
                throttle = 0.0,
                accelerationX = 123.0
            )
        }

        val result = Telemetry1BrakingEstimator().estimateLapRts(points, BrakeCalibration.fallback())

        assertTrue(result.all { (it.brakingContributionUncertaintyG ?: Double.NaN).isFinite() })
        assertTrue(result.all { (it.brakingConfidencePct ?: -1.0) in 0.0..100.0 })
    }

    @Test
    fun fallbackCalibrationIsExplicitlyUncalibrated() {
        val calibration = Telemetry1BrakingEstimator().fitSessionCoastdown(emptyList())
        assertFalse(calibration.isCalibrated)
        assertTrue(calibration.coastSampleCount == 0)
    }

    private fun buildLiftOffLap(lapIndex: Int): List<TelemetryPoint> {
        val gear = 5 + lapIndex
        var speedMs = 88.0 - lapIndex * 9.0
        return (0 until 120).map { index ->
            val rpm = 7_800 + lapIndex * 1_100 + (index % 30) * 35
            val drs = if (index % 45 < 20) 1 else 0
            val rpmFeature = (rpm / 12_000.0 - 0.75).coerceIn(-0.75, 0.75)
            val gearFeature = (gear - 5.0) / 3.0
            val decelG = 0.12 + 0.00012 * speedMs * speedMs +
                0.035 * rpmFeature + 0.025 * gearFeature +
                if (drs > 0) 0.025 * (speedMs / 90.0) * (speedMs / 90.0) else 0.0
            val time = lapIndex * 100_000L + index * 270L
            val point = point(
                timeMs = time,
                speedKph = speedMs * 3.6,
                brake = false,
                throttle = 0.0,
                rpm = rpm,
                gear = gear,
                drs = drs,
                accelerationX = -decelG * 9.80665,
                accelerationY = 0.0
            )
            speedMs = (speedMs - decelG * 9.80665 * 0.27).coerceAtLeast(10.0)
            point
        }
    }

    private fun point(
        timeMs: Long,
        speedKph: Double,
        brake: Boolean,
        throttle: Double,
        rpm: Int = 9_000,
        gear: Int = 6,
        drs: Int = 0,
        accelerationX: Double? = null,
        accelerationY: Double? = null
    ) = TelemetryPoint(
        date = Instant.EPOCH.plusMillis(timeMs),
        speed = speedKph,
        rpm = rpm,
        gear = gear,
        throttle = throttle,
        brake = brake,
        drs = drs,
        accelerationX = accelerationX,
        accelerationY = accelerationY
    )
}
