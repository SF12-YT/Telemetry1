package com.sf12.telemetry1.data

import kotlin.math.atan
import kotlin.math.hypot

/**
 * Diagnostic steering-angle estimate from archived track geometry.
 *
 * This is a no-slip bicycle-model baseline, not measured driver input.
 * FastF1 archive XY values are scaled by approximately 10 relative to metres
 * in the audited TracingInsights files. The 50 m centred window is used to
 * suppress the local noise seen with shorter curvature windows.
 */
data class SteeringAngleEstimate(
    val curvaturePerMetre: Double,
    val frontWheelAngleDegrees: Double,
    val steeringWheelAngleDegrees: Double,
    val windowMetres: Double,
    val wheelbaseMetres: Double,
    val steeringRatio: Double
)

object SteeringAngleEstimator {
    const val WINDOW_METRES = 50.0
    const val XY_METRES_PER_ARCHIVE_UNIT = 0.1
    const val MAX_SAMPLE_GAP_SECONDS = 0.5
    const val PROVISIONAL_STEERING_RATIO = 8.0

    private const val HALF_WINDOW_METRES = WINDOW_METRES / 2.0
    private const val WHEELBASE_PRE_2026_METRES = 3.6
    private const val WHEELBASE_2026_PLUS_METRES = 3.4

    /** Regulatory maximum used as a baseline, not a verified Red Bull chassis measurement. */
    fun baselineWheelbaseMetres(year: Int): Double =
        if (year >= 2026) WHEELBASE_2026_PLUS_METRES else WHEELBASE_PRE_2026_METRES

    /**
     * Estimate at a fractional telemetry-list index, preserving playback interpolation.
     * A cursor that falls inside a broken sample pair is rejected instead of bridged.
     */
    fun estimateAtPosition(
        points: List<TelemetryPoint>,
        position: Double,
        year: Int
    ): SteeringAngleEstimate? {
        if (points.size < 3 || !position.isFinite()) return null
        val bounded = position.coerceIn(0.0, points.lastIndex.toDouble())
        val lower = bounded.toInt()
        val upper = (lower + 1).coerceAtMost(points.lastIndex)
        val fraction = bounded - lower
        val a = points[lower]
        val b = points[upper]
        val distanceA = a.distance?.takeIf { it.isFinite() } ?: return null
        val targetDistance = if (upper == lower || fraction <= 1e-9) {
            distanceA
        } else {
            if (!isContinuous(a, b)) return null
            val distanceB = b.distance?.takeIf { it.isFinite() } ?: return null
            distanceA + (distanceB - distanceA) * fraction
        }
        return estimateAtDistance(points, targetDistance, year)
    }

    /** Estimate only when the full centred spatial window exists inside one continuous run. */
    fun estimateAtDistance(
        points: List<TelemetryPoint>,
        targetDistanceMetres: Double,
        year: Int
    ): SteeringAngleEstimate? {
        if (points.size < 3 || !targetDistanceMetres.isFinite()) return null
        val requiredStart = targetDistanceMetres - HALF_WINDOW_METRES
        val requiredEnd = targetDistanceMetres + HALF_WINDOW_METRES
        val run = continuousRuns(points).firstOrNull { segment ->
            val firstDistance = segment.first().distance ?: return@firstOrNull false
            val lastDistance = segment.last().distance ?: return@firstOrNull false
            firstDistance <= requiredStart && lastDistance >= requiredEnd
        } ?: return null

        val before = interpolateAtDistance(run, requiredStart) ?: return null
        val centre = interpolateAtDistance(run, targetDistanceMetres) ?: return null
        val after = interpolateAtDistance(run, requiredEnd) ?: return null

        val ab = hypot(centre.xMetres - before.xMetres, centre.yMetres - before.yMetres)
        val bc = hypot(after.xMetres - centre.xMetres, after.yMetres - centre.yMetres)
        val ca = hypot(before.xMetres - after.xMetres, before.yMetres - after.yMetres)
        val denominator = ab * bc * ca
        if (!denominator.isFinite() || denominator <= 1e-9) return null

        val cross = (centre.xMetres - before.xMetres) *
            (after.yMetres - before.yMetres) -
            (centre.yMetres - before.yMetres) *
            (after.xMetres - before.xMetres)
        val curvature = 2.0 * cross / denominator
        if (!curvature.isFinite()) return null

        val wheelbase = baselineWheelbaseMetres(year)
        val frontWheelAngle = Math.toDegrees(atan(wheelbase * curvature))
        val steeringWheelAngle = frontWheelAngle * PROVISIONAL_STEERING_RATIO
        if (!frontWheelAngle.isFinite() || !steeringWheelAngle.isFinite()) return null

        return SteeringAngleEstimate(
            curvaturePerMetre = curvature,
            frontWheelAngleDegrees = frontWheelAngle,
            steeringWheelAngleDegrees = steeringWheelAngle,
            windowMetres = WINDOW_METRES,
            wheelbaseMetres = wheelbase,
            steeringRatio = PROVISIONAL_STEERING_RATIO
        )
    }

    private data class GeometryPoint(val xMetres: Double, val yMetres: Double)

    private fun continuousRuns(points: List<TelemetryPoint>): List<List<TelemetryPoint>> {
        val runs = mutableListOf<List<TelemetryPoint>>()
        var current = mutableListOf<TelemetryPoint>()

        fun finishRun() {
            if (current.size >= 2) runs += current
            current = mutableListOf()
        }

        for (point in points) {
            if (!hasGeometry(point)) {
                finishRun()
                continue
            }
            val previous = current.lastOrNull()
            if (previous == null) {
                current += point
            } else if (isContinuous(previous, point)) {
                current += point
            } else {
                finishRun()
                current += point
            }
        }
        finishRun()
        return runs
    }

    private fun hasGeometry(point: TelemetryPoint): Boolean =
        point.distance?.isFinite() == true &&
            point.x?.isFinite() == true &&
            point.y?.isFinite() == true

    private fun isContinuous(a: TelemetryPoint, b: TelemetryPoint): Boolean {
        if (!hasGeometry(a) || !hasGeometry(b)) return false
        val elapsedSeconds = (b.date.toEpochMilli() - a.date.toEpochMilli()) / 1000.0
        val distanceDelta = (b.distance ?: return false) - (a.distance ?: return false)
        val dx = ((b.x ?: return false) - (a.x ?: return false)) * XY_METRES_PER_ARCHIVE_UNIT
        val dy = ((b.y ?: return false) - (a.y ?: return false)) * XY_METRES_PER_ARCHIVE_UNIT
        return elapsedSeconds > 0.0 &&
            elapsedSeconds <= MAX_SAMPLE_GAP_SECONDS &&
            distanceDelta > 0.0 &&
            hypot(dx, dy) > 1e-9
    }

    private fun interpolateAtDistance(
        run: List<TelemetryPoint>,
        targetDistance: Double
    ): GeometryPoint? {
        val firstDistance = run.first().distance ?: return null
        val lastDistance = run.last().distance ?: return null
        if (targetDistance < firstDistance || targetDistance > lastDistance) return null

        for (index in 0 until run.lastIndex) {
            val a = run[index]
            val b = run[index + 1]
            val da = a.distance ?: continue
            val db = b.distance ?: continue
            if (targetDistance < da || targetDistance > db || db <= da) continue
            val fraction = ((targetDistance - da) / (db - da)).coerceIn(0.0, 1.0)
            val ax = a.x ?: return null
            val ay = a.y ?: return null
            val bx = b.x ?: return null
            val by = b.y ?: return null
            return GeometryPoint(
                xMetres = (ax + (bx - ax) * fraction) * XY_METRES_PER_ARCHIVE_UNIT,
                yMetres = (ay + (by - ay) * fraction) * XY_METRES_PER_ARCHIVE_UNIT
            )
        }

        if (targetDistance == lastDistance) {
            val last = run.last()
            return GeometryPoint(
                (last.x ?: return null) * XY_METRES_PER_ARCHIVE_UNIT,
                (last.y ?: return null) * XY_METRES_PER_ARCHIVE_UNIT
            )
        }
        return null
    }
}
