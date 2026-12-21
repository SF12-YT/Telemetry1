package com.sf12.telemetry1.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import kotlin.math.roundToInt

class RtsSpeedSmootherV398Test {
    @Test
    fun recoversSustainedLongitudinalDecelerationFromSpeedOnly() {
        val acceleration = -4.0
        val points = (0..24).map { index ->
            val time = index * 270L
            val seconds = time / 1_000.0
            val speedMps = 80.0 + acceleration * seconds
            point(time, speedMps * 3.6, gear = 6, accelerationX = 999.0)
        }

        val result = RtsSpeedSmootherV398().smooth(points)
        val interior = result.subList(5, result.lastIndex - 4)
        val meanAcceleration = interior.map { it.accelerationMps2 }.average()

        assertTrue("smoothed acceleration should recover the sustained deceleration", kotlin.math.abs(meanAcceleration - acceleration) < 0.65)
        assertTrue(result.all { it.accelerationVariance.isFinite() && it.accelerationVariance > 0.0 })
    }

    @Test
    fun recoversDecelerationWithQuantisedSpeedAndIrregularSampling() {
        val intervals = listOf(250L, 290L, 270L, 280L, 260L, 270L)
        var timeMs = 0L
        var intervalIndex = 0
        val points = (0..24).map { index ->
            if (index > 0) {
                timeMs += intervals[intervalIndex % intervals.size]
                intervalIndex++
            }
            val trueSpeedMps = 80.0 - 4.0 * (timeMs / 1_000.0)
            val quantisedKph = (trueSpeedMps * 3.6).roundToInt().toDouble()
            point(timeMs, quantisedKph, 6)
        }

        val result = RtsSpeedSmootherV398().smooth(points)
        val meanAcceleration = result.subList(5, result.lastIndex - 4)
            .map { it.accelerationMps2 }
            .average()

        assertTrue("RTS should tolerate 3.7 Hz-like irregular, quantised speed", kotlin.math.abs(meanAcceleration + 4.0) < 1.0)
    }

    @Test
    fun archiveAccelerationDoesNotAlterSpeedOnlyRtsResult() {
        val first = (0..15).map { index ->
            val time = index * 270L
            point(time, (80.0 - index * 0.8) * 3.6, 6, accelerationX = -30.0)
        }
        val second = first.map { it.copy(accelerationX = 45.0) }

        val smoother = RtsSpeedSmootherV398()
        val a = smoother.smooth(first)
        val b = smoother.smooth(second)

        assertEquals(a.map { it.accelerationMps2 }, b.map { it.accelerationMps2 })
    }

    @Test
    fun gearChangeSamplesAreMarkedForObservationVarianceInflation() {
        val points = (0..12).map { index ->
            val gear = if (index == 6) 7 else 6
            point(index * 270L, (75.0 - index * 0.4) * 3.6, gear)
        }

        val result = RtsSpeedSmootherV398().smooth(points)

        assertTrue(result[6].shiftObservationInflated)
        assertTrue(result[5].shiftObservationInflated)
        assertTrue(result[7].shiftObservationInflated)
    }

    @Test(expected = BrakingNumericalExceptionV398::class)
    fun smootherRejectsUnsplitTelemetryGap() {
        RtsSpeedSmootherV398().smooth(
            listOf(point(0L, 250.0, 6), point(3_000L, 240.0, 6))
        )
    }

    private fun point(
        timeMs: Long,
        speedKph: Double,
        gear: Int,
        accelerationX: Double? = null
    ) = TelemetryPoint(
        date = Instant.EPOCH.plusMillis(timeMs),
        speed = speedKph,
        rpm = 10_000,
        gear = gear,
        throttle = 0.0,
        brake = false,
        drs = 0,
        accelerationX = accelerationX,
        accelerationY = 0.0
    )
}
