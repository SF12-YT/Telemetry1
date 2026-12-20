package com.sf12.telemetry1.data

import kotlin.math.max

data class RtsSmoothedSampleV398(
    val speedMps: Double,
    val accelerationMps2: Double,
    val accelerationVariance: Double,
    val shiftObservationInflated: Boolean
)

/**
 * Two-state constant-acceleration Kalman filter with an offline RTS backward
 * pass. Speed is the only longitudinal observation: archive acc_x is not
 * treated as an independent sensor because it is derived from speed.
 */
class RtsSpeedSmootherV398(
    private val speedObservationVariance: Double = 0.04,
    private val jerkSpectralDensity: Double = 4.0,
    private val shiftVarianceMultiplier: Double = 6.0
) {
    init {
        require(speedObservationVariance > 0.0 && speedObservationVariance.isFinite())
        require(jerkSpectralDensity > 0.0 && jerkSpectralDensity.isFinite())
        require(shiftVarianceMultiplier >= 1.0 && shiftVarianceMultiplier.isFinite())
    }

    fun smooth(points: List<TelemetryPoint>): List<RtsSmoothedSampleV398> {
        if (points.isEmpty()) return emptyList()
        val observations = points.map { point ->
            val speed = point.speed / 3.6
            if (!speed.isFinite() || speed < 0.0) {
                throw BrakingNumericalExceptionV398("RTS smoother received invalid speed")
            }
            speed
        }
        if (points.size == 1) {
            return listOf(RtsSmoothedSampleV398(observations[0], 0.0, 36.0, false))
        }

        val count = points.size
        val filteredState = Array(count) { DoubleArray(2) }
        val filteredCov = Array(count) { DoubleArray(4) }
        val predictedState = Array(count) { DoubleArray(2) }
        val predictedCov = Array(count) { DoubleArray(4) }
        val transitions = Array(count) { doubleArrayOf(1.0, 0.0, 0.0, 1.0) }
        val shiftInflated = BooleanArray(count)

        filteredState[0][0] = observations[0]
        filteredState[0][1] = 0.0
        filteredCov[0] = doubleArrayOf(0.25, 0.0, 0.0, 36.0)
        predictedState[0] = filteredState[0].copyOf()
        predictedCov[0] = filteredCov[0].copyOf()

        for (index in 1 until count) {
            val dt = (points[index].date.toEpochMilli() - points[index - 1].date.toEpochMilli()) / 1_000.0
            if (!dt.isFinite() || dt <= 0.0 || dt > 2.0) {
                throw BrakingNumericalExceptionV398("RTS smoother received a discontinuous segment")
            }

            val f = doubleArrayOf(1.0, dt, 0.0, 1.0)
            transitions[index] = f
            val prior = filteredState[index - 1]
            val p = filteredCov[index - 1]
            val xPred = doubleArrayOf(prior[0] + dt * prior[1], prior[1])
            val q = jerkSpectralDensity
            val q00 = q * dt * dt * dt / 3.0
            val q01 = q * dt * dt / 2.0
            val q11 = q * dt
            val p00 = p[0] + dt * (p[1] + p[2]) + dt * dt * p[3] + q00
            val p01 = p[1] + dt * p[3] + q01
            val p10 = p[2] + dt * p[3] + q01
            val p11 = p[3] + q11
            val pPred = doubleArrayOf(p00, p01, p10, p11)
            predictedState[index] = xPred
            predictedCov[index] = pPred

            val shift = (points[index].gear in 1..8 && points[index - 1].gear in 1..8 &&
                points[index].gear != points[index - 1].gear) ||
                (index + 1 < count && points[index].gear in 1..8 &&
                    points[index + 1].gear in 1..8 && points[index].gear != points[index + 1].gear)
            shiftInflated[index] = shift
            val r = speedObservationVariance * if (shift) shiftVarianceMultiplier else 1.0
            val innovationVariance = pPred[0] + r
            if (!innovationVariance.isFinite() || innovationVariance <= 1e-12) {
                throw BrakingNumericalExceptionV398("RTS smoother innovation covariance is singular")
            }

            val k0 = pPred[0] / innovationVariance
            val k1 = pPred[2] / innovationVariance
            val innovation = observations[index] - xPred[0]
            val xFiltered = doubleArrayOf(
                xPred[0] + k0 * innovation,
                xPred[1] + k1 * innovation
            )

            // Joseph-form covariance update for numerical stability.
            val a00 = 1.0 - k0
            val a10 = -k1
            val joseph00 = a00 * a00 * pPred[0] + k0 * k0 * r
            val joseph01 = a00 * (a10 * pPred[0] + pPred[1]) + k0 * k1 * r
            val joseph10 = a00 * (a10 * pPred[0] + pPred[2]) + k1 * k0 * r
            val joseph11 = a10 * a10 * pPred[0] + a10 * (pPred[1] + pPred[2]) +
                pPred[3] + k1 * k1 * r
            val offDiagonal = (joseph01 + joseph10) / 2.0
            val pFiltered = doubleArrayOf(
                max(1e-12, joseph00), offDiagonal,
                offDiagonal, max(1e-12, joseph11)
            )
            if (xFiltered.any { !it.isFinite() } || pFiltered.any { !it.isFinite() }) {
                throw BrakingNumericalExceptionV398("RTS smoother filter state became non-finite")
            }
            filteredState[index] = xFiltered
            filteredCov[index] = pFiltered
        }

        val smoothedState = Array(count) { filteredState[it].copyOf() }
        val smoothedCov = Array(count) { filteredCov[it].copyOf() }
        for (index in count - 2 downTo 0) {
            val dt = (points[index + 1].date.toEpochMilli() - points[index].date.toEpochMilli()) / 1_000.0
            val f = transitions[index + 1]
            val pf = filteredCov[index]
            val pp = predictedCov[index + 1]
            val inverse = inverse2x2(pp)
                ?: throw BrakingNumericalExceptionV398("RTS smoother predicted covariance is singular")

            // C = P(filtered) * F' * inverse(P(predicted)).
            val pfFt = doubleArrayOf(
                pf[0] + dt * pf[1], pf[2] + dt * pf[3],
                pf[1], pf[3]
            )
            val gain = multiply2x2(pfFt, inverse)
            val deltaState = doubleArrayOf(
                smoothedState[index + 1][0] - predictedState[index + 1][0],
                smoothedState[index + 1][1] - predictedState[index + 1][1]
            )
            val correction = multiply2x2Vector(gain, deltaState)
            smoothedState[index][0] = filteredState[index][0] + correction[0]
            smoothedState[index][1] = filteredState[index][1] + correction[1]

            val covarianceDelta = doubleArrayOf(
                smoothedCov[index + 1][0] - pp[0],
                smoothedCov[index + 1][1] - pp[1],
                smoothedCov[index + 1][2] - pp[2],
                smoothedCov[index + 1][3] - pp[3]
            )
            val correctionCov = multiply2x2(multiply2x2(gain, covarianceDelta), transpose2x2(gain))
            smoothedCov[index] = doubleArrayOf(
                max(1e-12, filteredCov[index][0] + correctionCov[0]),
                (filteredCov[index][1] + correctionCov[1] + filteredCov[index][2] + correctionCov[2]) / 2.0,
                (filteredCov[index][1] + correctionCov[1] + filteredCov[index][2] + correctionCov[2]) / 2.0,
                max(1e-12, filteredCov[index][3] + correctionCov[3])
            )
            if (smoothedState[index].any { !it.isFinite() } || smoothedCov[index].any { !it.isFinite() }) {
                throw BrakingNumericalExceptionV398("RTS smoother backward pass became non-finite")
            }
        }

        return points.indices.map { index ->
            RtsSmoothedSampleV398(
                speedMps = smoothedState[index][0],
                accelerationMps2 = smoothedState[index][1],
                accelerationVariance = max(1e-12, smoothedCov[index][3]),
                shiftObservationInflated = shiftInflated[index]
            )
        }
    }

    private fun inverse2x2(a: DoubleArray): DoubleArray? {
        val determinant = a[0] * a[3] - a[1] * a[2]
        if (!determinant.isFinite() || determinant <= 1e-14) return null
        val inverse = doubleArrayOf(a[3] / determinant, -a[1] / determinant, -a[2] / determinant, a[0] / determinant)
        return inverse.takeIf { values -> values.all { it.isFinite() } }
    }

    private fun multiply2x2(a: DoubleArray, b: DoubleArray): DoubleArray = doubleArrayOf(
        a[0] * b[0] + a[1] * b[2],
        a[0] * b[1] + a[1] * b[3],
        a[2] * b[0] + a[3] * b[2],
        a[2] * b[1] + a[3] * b[3]
    )

    private fun multiply2x2Vector(a: DoubleArray, x: DoubleArray): DoubleArray = doubleArrayOf(
        a[0] * x[0] + a[1] * x[1],
        a[2] * x[0] + a[3] * x[1]
    )

    private fun transpose2x2(a: DoubleArray): DoubleArray = doubleArrayOf(a[0], a[2], a[1], a[3])
}
