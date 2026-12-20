package com.sf12.telemetry1.data

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

data class BrakeCalibration(
    val c0: Double,
    val c2: Double,
    val rpmCoefficientG: Double,
    val gearCoefficientG: Double,
    val drsCoefficientG: Double,
    val coastSampleCount: Int,
    val contributingLapCount: Int,
    val isCalibrated: Boolean
) {
    companion object {
        fun fallback() = BrakeCalibration(
            c0 = 0.08,
            c2 = 0.00014,
            rpmCoefficientG = 0.0,
            gearCoefficientG = 0.0,
            drsCoefficientG = 0.0,
            coastSampleCount = 0,
            contributingLapCount = 0,
            isCalibrated = false
        )
    }
}

/**
 * Multi-signal reconstruction of non-braking deceleration and braking utilisation.
 *
 * TracingInsights acc_x is already a smoothed derivative of speed, not an
 * independent IMU measurement. It is blended with a fresh speed-derived slope
 * to reduce quantisation/noise sensitivity without pretending the two are
 * independent sensors. acc_y is derived from track curvature and is used to
 * account for combined lateral/longitudinal grip demand.
 *
 * The lift-off model is fitted from brake-off, near-zero-throttle samples and
 * uses speed, RPM, gear and DRS. Its residual can still contain MGU-K
 * harvesting, imperfect engine-braking modelling and hydraulic braking.
 * "Braking utilisation" is therefore an experimental proxy, not measured
 * pedal travel or hydraulic pressure.
 */
class Telemetry1BrakingEstimator(
    private val quantile: Double = 0.15,
    private val minimumCoastSamples: Int = 30,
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
        val features = ArrayList<DoubleArray>()
        val decelerations = ArrayList<Double>()
        var contributingLaps = 0

        sessionLaps.forEach { lap ->
            if (lap.size < 3) return@forEach
            val dynamics = computeDynamics(lap)
            var contributed = false

            lap.forEachIndexed { index, point ->
                val speedMs = point.speed.coerceAtLeast(0.0) / 3.6
                val lateralG = point.accelerationY?.let { abs(it / GRAVITY) }
                val stableGear = hasStableGear(lap, index)
                val decel = dynamics.observedDecelerationG[index]

                // Lift-off samples form the non-hydraulic baseline. Exclude
                // gear changes and strong cornering so curvature transients
                // do not contaminate the coastdown fit.
                val liftOffSample = !point.brake &&
                    point.throttle <= 3.0 &&
                    point.rpm > 1_000 &&
                    point.gear in 1..8 &&
                    stableGear &&
                    (lateralG == null || lateralG <= 2.5) &&
                    speedMs >= 5.0 &&
                    decel.isFinite() &&
                    decel > 0.02 &&
                    decel < 2.2

                if (liftOffSample) {
                    features += featureVector(point)
                    decelerations += decel
                    contributed = true
                }
            }
            if (contributed) contributingLaps++
        }

        if (features.size < minimumCoastSamples) return BrakeCalibration.fallback()

        val speedValues = features.map { sqrt(it[1]) * 90.0 }
        val speedSpan = (speedValues.maxOrNull() ?: 0.0) - (speedValues.minOrNull() ?: 0.0)
        if (speedSpan < 15.0) return BrakeCalibration.fallback()

        val coefficients = fitLowerQuantile(features, decelerations)
            ?: return BrakeCalibration.fallback()

        return BrakeCalibration(
            c0 = coefficients[0],
            c2 = coefficients[1] / SPEED_SCALE_SQUARED,
            rpmCoefficientG = coefficients[2],
            gearCoefficientG = coefficients[3],
            drsCoefficientG = coefficients[4],
            coastSampleCount = features.size,
            contributingLapCount = contributingLaps,
            isCalibrated = true
        )
    }

    /**
     * RTS-calibrated variant used by the V3.9.8 post-load pipeline.
     * Longitudinal acceleration is derived from speed observations only;
     * archive acc_x is deliberately excluded because it is not independent.
     */
    fun fitSessionCoastdownRts(sessionLaps: List<List<TelemetryPoint>>): BrakeCalibration {
        val features = ArrayList<DoubleArray>()
        val decelerations = ArrayList<Double>()
        var contributingLaps = 0

        sessionLaps.forEach { lap ->
            if (lap.size < 3) return@forEach
            var contributed = false
            for ((start, endExclusive) in splitOnDiscontinuitiesV398(lap, 2.0)) {
                val segment = lap.subList(start, endExclusive)
                if (segment.size < 3) continue
                val smoothed = try {
                    RtsSpeedSmootherV398().smooth(segment)
                } catch (_: BrakingNumericalExceptionV398) {
                    continue
                }
                segment.forEachIndexed { index, point ->
                    val speedMs = point.speed.coerceAtLeast(0.0) / 3.6
                    val lateralG = point.accelerationY?.let { abs(it / GRAVITY) }
                    val stableGear = hasStableGear(segment, index)
                    val decel = -smoothed[index].accelerationMps2 / GRAVITY
                    val liftOffSample = !point.brake &&
                        point.throttle <= 3.0 &&
                        point.rpm > 1_000 &&
                        point.gear in 1..8 &&
                        stableGear &&
                        (lateralG == null || lateralG <= 2.5) &&
                        speedMs >= 5.0 &&
                        decel.isFinite() &&
                        decel > 0.02 &&
                        decel < 2.2

                    if (liftOffSample) {
                        features += featureVector(point)
                        decelerations += decel
                        contributed = true
                    }
                }
            }
            if (contributed) contributingLaps++
        }

        if (features.size < minimumCoastSamples) return BrakeCalibration.fallback()
        val speedValues = features.map { sqrt(it[1]) * 90.0 }
        val speedSpan = (speedValues.maxOrNull() ?: 0.0) - (speedValues.minOrNull() ?: 0.0)
        if (speedSpan < 15.0) return BrakeCalibration.fallback()

        val coefficients = fitLowerQuantile(features, decelerations)
            ?: return BrakeCalibration.fallback()
        return BrakeCalibration(
            c0 = coefficients[0],
            c2 = coefficients[1] / SPEED_SCALE_SQUARED,
            rpmCoefficientG = coefficients[2],
            gearCoefficientG = coefficients[3],
            drsCoefficientG = coefficients[4],
            coastSampleCount = features.size,
            contributingLapCount = contributingLaps,
            isCalibrated = true
        )
    }

    /**
     * Offline speed-only RTS estimate. Its acceleration uncertainty is
     * propagated into brakingContributionUncertaintyG; this remains a
     * deceleration-derived proxy, not measured hydraulic pedal percentage.
     */
    fun estimateLapRts(
        points: List<TelemetryPoint>,
        calibration: BrakeCalibration
    ): List<TelemetryPoint> {
        if (points.isEmpty()) return points
        val smoothed = RtsSpeedSmootherV398().smooth(points)

        return points.mapIndexed { index, point ->
            val observedDeceleration = -smoothed[index].accelerationMps2 / GRAVITY
            val passiveBaseline = predictLiftOffBaseline(point, calibration)
            val residual = max(0.0, observedDeceleration - passiveBaseline)
            val retainedResidual = if (!point.brake && residual < 0.05) 0.0 else residual

            val speedMs = point.speed.coerceAtLeast(0.0) / 3.6
            val totalGripEnvelope = max(0.5, gripBaseG + aeroGripK * speedMs * speedMs)
            val lateralG = point.accelerationY?.let { abs(it / GRAVITY) } ?: 0.0
            val lateralDemand = lateralG.coerceIn(0.0, totalGripEnvelope * 0.95)
            val availableLongitudinalGrip = sqrt(
                max(0.25, totalGripEnvelope * totalGripEnvelope - lateralDemand * lateralDemand)
            )
            val utilisation = (retainedResidual / availableLongitudinalGrip * 100.0)
                .coerceIn(0.0, 100.0)
            val uncertaintyG = sqrt(max(1e-12, smoothed[index].accelerationVariance)) / GRAVITY

            var confidence = if (calibration.isCalibrated) 52.0 else 30.0
            if (point.rpm > 1_000) confidence += 7.0
            if (point.gear in 1..8) confidence += 7.0
            if (point.throttle.isFinite()) confidence += 7.0
            if (point.accelerationY?.isFinite() == true) confidence += 8.0
            if (point.brake) confidence += 5.0
            if (point.drs >= 0) confidence += 4.0
            confidence -= (uncertaintyG * 30.0).coerceIn(0.0, 45.0)

            point.copy(
                residualDecelerationG = retainedResidual,
                brakingUtilisationPct = utilisation,
                brakingConfidencePct = confidence.coerceIn(0.0, 100.0),
                brakingContributionUncertaintyG = uncertaintyG
            )
        }
    }

    fun estimateLap(
        points: List<TelemetryPoint>,
        calibration: BrakeCalibration
    ): List<TelemetryPoint> {
        if (points.isEmpty()) return points
        val dynamics = computeDynamics(points)

        return points.mapIndexed { index, point ->
            val observedDeceleration = dynamics.observedDecelerationG[index].takeIf { it.isFinite() } ?: 0.0
            val passiveBaseline = predictLiftOffBaseline(point, calibration)
            val residual = max(0.0, observedDeceleration - passiveBaseline)

            // Keep meaningful off-switch deceleration: it can begin before the
            // binary brake channel changes and can also include energy recovery.
            val retainedResidual = if (!point.brake && residual < 0.05) 0.0 else residual

            val speedMs = point.speed.coerceAtLeast(0.0) / 3.6
            val totalGripEnvelope = max(0.5, gripBaseG + aeroGripK * speedMs * speedMs)
            val lateralG = point.accelerationY?.let { abs(it / GRAVITY) } ?: 0.0
            val lateralDemand = lateralG.coerceIn(0.0, totalGripEnvelope * 0.95)
            val availableLongitudinalGrip = sqrt(
                max(0.25, totalGripEnvelope * totalGripEnvelope - lateralDemand * lateralDemand)
            )
            val utilisation = (retainedResidual / availableLongitudinalGrip * 100.0)
                .coerceIn(0.0, 100.0)

            val confidence = calculateConfidence(
                point = point,
                dynamics = dynamics,
                index = index,
                calibrated = calibration.isCalibrated
            )

            point.copy(
                residualDecelerationG = retainedResidual,
                brakingUtilisationPct = utilisation,
                brakingConfidencePct = confidence
            )
        }
    }

    private fun predictLiftOffBaseline(point: TelemetryPoint, calibration: BrakeCalibration): Double {
        val speedMs = point.speed.coerceAtLeast(0.0) / 3.6
        val rpmFeature = if (point.rpm > 0) {
            (point.rpm / 12_000.0 - 0.75).coerceIn(-0.75, 0.75)
        } else {
            0.0
        }
        val gearFeature = if (point.gear in 1..8) {
            ((point.gear - 5.0) / 3.0).coerceIn(-1.33, 1.0)
        } else {
            0.0
        }
        val drsFeature = if (isDrsOpen(point.drs)) 1.0 else 0.0

        // Aero/rolling drag remains at every throttle position. The RPM/gear
        // component represents lift-off drivetrain drag, so taper it away as
        // the driver reapplies throttle rather than subtracting full engine
        // braking during powered acceleration.
        val liftOffFraction = (1.0 - point.throttle.coerceIn(0.0, 100.0) / 100.0)
        val speedSquaredFeature = (speedMs / 90.0) * (speedMs / 90.0)
        val aeroAndRolling = calibration.c0 +
            calibration.c2 * speedMs * speedMs +
            calibration.drsCoefficientG * speedSquaredFeature * drsFeature
        val drivetrain = (
            calibration.rpmCoefficientG * rpmFeature +
                calibration.gearCoefficientG * gearFeature
            ) * liftOffFraction

        return (aeroAndRolling + drivetrain).coerceIn(0.0, 2.5)
    }

    /**
     * Features are scaled to keep the small robust regression well conditioned:
     * [intercept, (speed / 90 m/s)^2, normalised RPM, normalised gear,
     * DRS-open (speed / 90 m/s)^2].
     */
    private fun featureVector(point: TelemetryPoint): DoubleArray {
        val speedMs = point.speed.coerceAtLeast(0.0) / 3.6
        val rpmFeature = if (point.rpm > 0) {
            (point.rpm / 12_000.0 - 0.75).coerceIn(-0.75, 0.75)
        } else {
            0.0
        }
        val gearFeature = if (point.gear in 1..8) {
            ((point.gear - 5.0) / 3.0).coerceIn(-1.33, 1.0)
        } else {
            0.0
        }
        return doubleArrayOf(
            1.0,
            (speedMs / 90.0) * (speedMs / 90.0),
            rpmFeature,
            gearFeature,
            ((speedMs / 90.0) * (speedMs / 90.0)) * if (isDrsOpen(point.drs)) 1.0 else 0.0
        )
    }

    private fun computeDynamics(points: List<TelemetryPoint>): Dynamics {
        val speedDeceleration = computeSpeedDecelerationG(points)
        val observed = DoubleArray(points.size)
        val accelerationFromArchive = DoubleArray(points.size) { Double.NaN }
        val confidenceAgreement = DoubleArray(points.size) { 0.75 }

        points.forEachIndexed { index, point ->
            val archiveLongitudinal = point.accelerationX
                ?.let { -it / GRAVITY }
                ?.takeIf { it.isFinite() && abs(it) <= 8.0 }

            if (archiveLongitudinal != null) {
                accelerationFromArchive[index] = archiveLongitudinal
                val speedValue = speedDeceleration[index]
                observed[index] = if (speedValue.isFinite()) {
                    // acc_x is a 3-point-smoothed speed derivative. Blend it
                    // with the local derivative rather than double-counting it.
                    archiveLongitudinal * 0.75 + speedValue * 0.25
                } else {
                    archiveLongitudinal
                }
                confidenceAgreement[index] = if (speedValue.isFinite()) {
                    (1.0 - abs(archiveLongitudinal - speedValue) / 2.0).coerceIn(0.0, 1.0)
                } else {
                    0.65
                }
            } else {
                observed[index] = speedDeceleration[index]
            }
        }

        return Dynamics(observed, speedDeceleration, accelerationFromArchive, confidenceAgreement)
    }

    /**
     * Finite differences use the actual sample timestamps. Missing/large gaps
     * are marked unavailable rather than being treated as zero acceleration.
     */
    private fun computeSpeedDecelerationG(points: List<TelemetryPoint>): DoubleArray {
        val count = points.size
        if (count < 2) return DoubleArray(count) { Double.NaN }

        val segmentSlopes = DoubleArray(count - 1) { Double.NaN }
        for (index in 0 until count - 1) {
            val start = points[index]
            val end = points[index + 1]
            val dt = (end.date.toEpochMilli() - start.date.toEpochMilli()) / 1_000.0
            if (dt <= 0.0 || dt > maximumDerivativeGapSeconds) continue

            val startSpeed = start.speed / 3.6
            val endSpeed = end.speed / 3.6
            segmentSlopes[index] = -(endSpeed - startSpeed) / dt / GRAVITY
        }

        return DoubleArray(count) { index ->
            val left = if (index > 0) segmentSlopes[index - 1] else Double.NaN
            val right = if (index < segmentSlopes.size) segmentSlopes[index] else Double.NaN
            when {
                left.isFinite() && right.isFinite() -> (left + right) / 2.0
                left.isFinite() -> left
                right.isFinite() -> right
                else -> Double.NaN
            }
        }
    }

    private fun calculateConfidence(
        point: TelemetryPoint,
        dynamics: Dynamics,
        index: Int,
        calibrated: Boolean
    ): Double {
        val archiveAccelerationAvailable = dynamics.archiveLongitudinalG[index].isFinite()
        val speedDerivativeAvailable = dynamics.speedDecelerationG[index].isFinite()
        val agreement = dynamics.confidenceAgreement[index]
        var score = 0.0

        // Most of the score comes from usable longitudinal dynamics and the
        // agreement between the archive-smoothed signal and local speed slope.
        if (archiveAccelerationAvailable && speedDerivativeAvailable) {
            score += 35.0 * agreement
        } else if (archiveAccelerationAvailable || speedDerivativeAvailable) {
            score += 20.0
        }
        if (point.rpm > 1_000) score += 8.0
        if (point.gear in 1..8) score += 8.0
        if (point.throttle.isFinite()) score += 8.0
        if (point.accelerationY?.isFinite() == true) score += 12.0
        if (calibrated) score += 20.0
        if (point.brake) score += 5.0
        if (point.drs >= 0) score += 4.0

        return score.coerceIn(0.0, 100.0)
    }

    private fun hasStableGear(points: List<TelemetryPoint>, index: Int): Boolean {
        val gear = points[index].gear
        if (gear !in 1..8) return false
        val previousMatches = index == 0 || points[index - 1].gear == gear
        val nextMatches = index == points.lastIndex || points[index + 1].gear == gear
        return previousMatches && nextMatches
    }

    /**
     * Iteratively reweighted asymmetric regression estimates the lower envelope
     * of lift-off deceleration. Ridge terms regularise the correlated RPM/gear
     * features so the model does not invent large drivetrain effects.
     */
    private fun fitLowerQuantile(
        features: List<DoubleArray>,
        decelerationG: List<Double>
    ): DoubleArray? {
        if (features.size != decelerationG.size || features.size < minimumCoastSamples) return null

        val featureCount = 5
        var coefficients = doubleArrayOf(0.08, 1.134, 0.0, 0.0, 0.0)
        val ridge = doubleArrayOf(1e-5, 1e-5, 0.12, 0.12, 0.08)

        repeat(60) {
            val matrix = Array(featureCount) { DoubleArray(featureCount) }
            val vector = DoubleArray(featureCount)

            for (index in features.indices) {
                val x = features[index]
                val residual = decelerationG[index] - dot(coefficients, x)
                val asymmetricWeight = if (residual >= 0.0) quantile else (1.0 - quantile)
                val robustWeight = if (abs(residual) > 0.10) 0.10 / abs(residual) else 1.0
                val weight = asymmetricWeight * robustWeight

                for (row in 0 until featureCount) {
                    vector[row] += weight * x[row] * decelerationG[index]
                    for (column in 0 until featureCount) {
                        matrix[row][column] += weight * x[row] * x[column]
                    }
                }
            }

            for (index in 0 until featureCount) matrix[index][index] += ridge[index]
            val solved = solveLinearSystem(matrix, vector) ?: return null
            val bounded = doubleArrayOf(
                solved[0].coerceIn(-0.20, 0.60),
                solved[1].coerceIn(0.05, 3.20),
                solved[2].coerceIn(-0.50, 0.50),
                solved[3].coerceIn(-0.50, 0.50),
                solved[4].coerceIn(-0.40, 0.40)
            )
            val delta = coefficients.indices.maxOf { abs(bounded[it] - coefficients[it]) }
            coefficients = bounded
            if (delta < 1e-7) return coefficients
        }

        return coefficients.takeIf { values -> values.all { it.isFinite() } }
    }

    private fun solveLinearSystem(matrix: Array<DoubleArray>, vector: DoubleArray): DoubleArray? {
        val size = vector.size
        val a = Array(size) { row -> matrix[row].copyOf() }
        val b = vector.copyOf()

        for (pivot in 0 until size) {
            var bestRow = pivot
            for (row in pivot + 1 until size) {
                if (abs(a[row][pivot]) > abs(a[bestRow][pivot])) bestRow = row
            }
            if (abs(a[bestRow][pivot]) < 1e-10) return null

            if (bestRow != pivot) {
                val rowSwap = a[pivot]
                a[pivot] = a[bestRow]
                a[bestRow] = rowSwap
                val valueSwap = b[pivot]
                b[pivot] = b[bestRow]
                b[bestRow] = valueSwap
            }

            val divisor = a[pivot][pivot]
            for (column in pivot until size) a[pivot][column] /= divisor
            b[pivot] /= divisor

            for (row in 0 until size) {
                if (row == pivot) continue
                val factor = a[row][pivot]
                if (abs(factor) < 1e-14) continue
                for (column in pivot until size) {
                    a[row][column] -= factor * a[pivot][column]
                }
                b[row] -= factor * b[pivot]
            }
        }
        return b.takeIf { values -> values.all { it.isFinite() } }
    }

    private fun dot(first: DoubleArray, second: DoubleArray): Double =
        first.indices.sumOf { first[it] * second[it] }

    private fun isDrsOpen(value: Int): Boolean = value > 0

    private data class Dynamics(
        val observedDecelerationG: DoubleArray,
        val speedDecelerationG: DoubleArray,
        val archiveLongitudinalG: DoubleArray,
        val confidenceAgreement: DoubleArray
    )

    private companion object {
        const val GRAVITY = 9.80665
        const val SPEED_SCALE_SQUARED = 90.0 * 90.0
    }
}
