package com.sf12.telemetry1.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import kotlin.math.atan

class SteeringAngleEstimatorTest {
    @Test
    fun circularPathProducesExpectedFrontAndSteeringWheelAngles() {
        val points = circlePoints(radiusMetres = 100.0, count = 141)
        val estimate = SteeringAngleEstimator.estimateAtDistance(points, 70.0, 2025)

        assertNotNull(estimate)
        estimate!!
        assertEquals(0.01, estimate.curvaturePerMetre, 0.0005)
        val expectedFront = Math.toDegrees(atan(3.6 * 0.01))
        assertEquals(expectedFront, estimate.frontWheelAngleDegrees, 0.05)
        assertEquals(expectedFront * 8.0, estimate.steeringWheelAngleDegrees, 0.1)
        assertEquals(50.0, estimate.windowMetres, 0.0)
    }

    @Test
    fun straightPathProducesNearZeroSteeringAngle() {
        val points = straightPoints(count = 121)
        val estimate = SteeringAngleEstimator.estimateAtDistance(points, 60.0, 2025)

        assertNotNull(estimate)
        assertEquals(0.0, estimate!!.curvaturePerMetre, 1e-8)
        assertEquals(0.0, estimate.steeringWheelAngleDegrees, 1e-6)
    }

    @Test
    fun temporalGapIsNeverBridgedByTheCurvatureWindow() {
        val points = circlePoints(radiusMetres = 100.0, count = 141, gapAt = 70)

        assertNull(SteeringAngleEstimator.estimateAtDistance(points, 69.0, 2025))
        assertNotNull(SteeringAngleEstimator.estimateAtDistance(points, 100.0, 2025))
    }

    @Test
    fun fractionalPlaybackPositionUsesInterpolatedDistance() {
        val points = circlePoints(radiusMetres = 100.0, count = 141)
        val estimate = SteeringAngleEstimator.estimateAtPosition(points, 70.5, 2025)

        assertNotNull(estimate)
        assertEquals(0.01, estimate!!.curvaturePerMetre, 0.0005)
    }

    @Test
    fun wheelbaseBaselineReflectsSeasonRegulationChange() {
        assertEquals(3.6, SteeringAngleEstimator.baselineWheelbaseMetres(2025), 0.0)
        assertEquals(3.4, SteeringAngleEstimator.baselineWheelbaseMetres(2026), 0.0)
    }

    @Test
    fun missingGeometryReturnsNoEstimate() {
        val points = circlePoints(radiusMetres = 100.0, count = 121)
            .map { it.copy(x = null, y = null) }
        assertNull(SteeringAngleEstimator.estimateAtDistance(points, 60.0, 2025))
    }

    private fun circlePoints(
        radiusMetres: Double,
        count: Int,
        gapAt: Int? = null
    ): List<TelemetryPoint> = (0 until count).map { index ->
        val distance = index.toDouble()
        val angle = distance / radiusMetres
        val xMetres = radiusMetres * kotlin.math.sin(angle)
        val yMetres = radiusMetres * (1.0 - kotlin.math.cos(angle))
        val extraGapMs = if (gapAt != null && index >= gapAt) 1_000L else 0L
        point(
            index = index,
            dateMillis = index * 100L + extraGapMs,
            distance = distance,
            x = xMetres / SteeringAngleEstimator.XY_METRES_PER_ARCHIVE_UNIT,
            y = yMetres / SteeringAngleEstimator.XY_METRES_PER_ARCHIVE_UNIT
        )
    }

    private fun straightPoints(count: Int): List<TelemetryPoint> = (0 until count).map { index ->
        point(
            index = index,
            dateMillis = index * 100L,
            distance = index.toDouble(),
            x = index * 10.0,
            y = 0.0
        )
    }

    private fun point(
        index: Int,
        dateMillis: Long,
        distance: Double,
        x: Double?,
        y: Double?
    ) = TelemetryPoint(
        date = Instant.ofEpochMilli(dateMillis),
        speed = 180.0,
        rpm = 10_000,
        gear = 7,
        throttle = 50.0,
        brake = false,
        drs = 0,
        x = x,
        y = y,
        distance = distance
    )
}
