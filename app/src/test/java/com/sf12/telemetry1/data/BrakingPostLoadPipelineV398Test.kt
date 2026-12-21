package com.sf12.telemetry1.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class BrakingPostLoadPipelineV398Test {
    @Test
    fun provenanceFramesPreventDelimiterCollisions() = runBlocking {
        val calibration = BrakeCalibration.fallback()
        val first = CalibrationScopeKeyV398("driver|x", "session", "stint", "digest")
        val second = CalibrationScopeKeyV398("driver", "x|session", "stint", "digest")

        assertEquals(first.deterministicId(), second.deterministicId())
        assertNotEquals(
            calibrationProvenanceDigestV398(first, calibration, emptySet()),
            calibrationProvenanceDigestV398(second, calibration, emptySet())
        )
    }

    @Test
    fun structuredCalibrationScopeCacheDoesNotCollideOnDelimiterIds() = runBlocking {
        val pipeline = BrakingPostLoadPipelineV398(Telemetry1BrakingEstimator())
        val coast = listOf(points(180.0))
        val firstScope = CalibrationScopeKeyV398("driver|x", "session", "stint", "")
        val secondScope = CalibrationScopeKeyV398("driver", "x|session", "stint", "")
        val first = pipeline.resolveCalibration(firstScope, coast) { BrakeCalibration.fallback() }
        val second = pipeline.resolveCalibration(secondScope, coast) { BrakeCalibration.fallback().copy(c0 = 0.11) }

        assertEquals(first.calibrationId, second.calibrationId)
        assertNotEquals(first.provenanceDigest, second.provenanceDigest)
        assertEquals(2, pipeline.cacheSizes().first)
    }

    @Test
    fun calibrationCacheHitsForSameInputsAndInvalidatesWhenInputsChange() = runBlocking {
        val pipeline = BrakingPostLoadPipelineV398(Telemetry1BrakingEstimator())
        val scope = CalibrationScopeKeyV398("4", "session-1", "SESSION_ALL", "")
        var calculations = 0

        val first = pipeline.resolveCalibration(scope, listOf(points(180.0))) {
            calculations++
            BrakeCalibration.fallback()
        }
        val hit = pipeline.resolveCalibration(scope, listOf(points(180.0))) {
            calculations++
            BrakeCalibration.fallback()
        }
        val changed = pipeline.resolveCalibration(scope, listOf(points(170.0))) {
            calculations++
            BrakeCalibration.fallback().copy(c0 = 0.09)
        }

        assertEquals(2, calculations)
        assertEquals(first.provenanceDigest, hit.provenanceDigest)
        assertNotEquals(first.coastInputsDigest, changed.coastInputsDigest)
    }

    @Test
    fun lapCacheKeySeparatesCalibrationProvenance() = runBlocking {
        val pipeline = BrakingPostLoadPipelineV398(Telemetry1BrakingEstimator())
        val samples = points(180.0)
        val calibration = BrakeCalibration.fallback()
        val firstScope = CalibrationScopeKeyV398("driver|x", "session", "stint", "coast")
        val secondScope = CalibrationScopeKeyV398("driver", "x|session", "stint", "coast")
        val firstCalibration = CachedCalibrationEntryV398(
            calibrationId = firstScope.deterministicId(),
            coastInputsDigest = "coast",
            provenanceDigest = calibrationProvenanceDigestV398(firstScope, calibration, emptySet()),
            scope = firstScope,
            calibration = calibration
        )
        val secondCalibration = firstCalibration.copy(
            scope = secondScope,
            provenanceDigest = calibrationProvenanceDigestV398(secondScope, calibration, emptySet())
        )

        val first = pipeline.estimateLap(LapTelemetryInputV398("4", "s1", "lap1", samples), firstCalibration)
        val second = pipeline.estimateLap(LapTelemetryInputV398("4", "s1", "lap1", samples), secondCalibration)

        assertNotEquals(first.key, second.key)
        assertNotEquals(first.key.calibrationProvenanceDigest, second.key.calibrationProvenanceDigest)
    }

    @Test
    fun changedLapTelemetryDigestInvalidatesDerivedCache() = runBlocking {
        val pipeline = BrakingPostLoadPipelineV398(Telemetry1BrakingEstimator())
        val scope = CalibrationScopeKeyV398("4", "session", "SESSION_ALL", "coast")
        val brakeCalibration = BrakeCalibration.fallback()
        val calibration = CachedCalibrationEntryV398(
            calibrationId = scope.deterministicId(),
            coastInputsDigest = "coast",
            provenanceDigest = calibrationProvenanceDigestV398(scope, brakeCalibration, emptySet()),
            scope = scope,
            calibration = brakeCalibration
        )

        val first = pipeline.estimateLap(
            LapTelemetryInputV398("4", "session", "lap-3", points(180.0)), calibration
        )
        val changed = pipeline.estimateLap(
            LapTelemetryInputV398("4", "session", "lap-3", points(175.0)), calibration
        )

        assertNotEquals(first.key.lapTelemetryDigest, changed.key.lapTelemetryDigest)
        assertEquals(0 to 2, pipeline.cacheSizes())
    }

    @Test
    fun discontinuitiesSplitSegmentsAndPreserveEverySample() = runBlocking {
        val samples = listOf(
            point(0L, 180.0),
            point(270L, 178.0),
            point(5_000L, 150.0),
            point(5_270L, 148.0)
        )
        val ranges = splitOnDiscontinuitiesV398(samples, 2.0)

        assertEquals(listOf(0 to 2, 2 to 4), ranges)
        assertEquals(samples.size, ranges.sumOf { it.second - it.first })
    }

    @Test
    fun cachedLapOutputIsReturnedOnRepeatedRequest() = runBlocking {
        val pipeline = BrakingPostLoadPipelineV398(Telemetry1BrakingEstimator())
        val scope = CalibrationScopeKeyV398("4", "session", "SESSION_ALL", "coast-digest")
        val brakeCalibration = BrakeCalibration.fallback()
        val calibration = CachedCalibrationEntryV398(
            calibrationId = scope.deterministicId(),
            coastInputsDigest = "coast-digest",
            provenanceDigest = calibrationProvenanceDigestV398(scope, brakeCalibration, emptySet()),
            scope = scope,
            calibration = brakeCalibration
        )
        val input = LapTelemetryInputV398("4", "session", "lap-2", points(180.0))

        val first = pipeline.estimateLap(input, calibration)
        val second = pipeline.estimateLap(input, calibration)

        assertEquals(first.key, second.key)
        assertEquals(first.samples, second.samples)
        assertTrue(input.samples.all {
            it.residualDecelerationG == null &&
                it.brakingUtilisationPct == null &&
                it.brakingConfidencePct == null &&
                it.brakingContributionUncertaintyG == null
        })
        assertEquals(0 to 1, pipeline.cacheSizes())
        assertTrue(first.segments.all { it.status == SegmentStatusV398.SUCCESS })
    }

    @Test
    fun clearDuringCalibrationComputePreventsStalePublicationAndRetries() = runBlocking {
        val pipeline = BrakingPostLoadPipelineV398(Telemetry1BrakingEstimator())
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger(0)
        val scope = CalibrationScopeKeyV398("4", "session-clear", "SESSION_ALL", "")

        val pending = async(Dispatchers.Default) {
            pipeline.resolveCalibration(scope, listOf(points(180.0))) {
                if (calls.incrementAndGet() == 1) {
                    entered.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                }
                BrakeCalibration.fallback()
            }
        }
        check(entered.await(5, TimeUnit.SECONDS))
        pipeline.clear()
        release.countDown()
        val resolved = pending.await()

        assertEquals(2, calls.get())
        assertEquals(1, pipeline.cacheSizes().first)
        assertEquals(1L, resolved.clearEpoch)
        assertTrue(resolved.publicationToken > 0L)
    }

    @Test
    fun cancellationWhileWaitingForCalibrationStripeDoesNotLeakLock() = runBlocking {
        val pipeline = BrakingPostLoadPipelineV398(Telemetry1BrakingEstimator())
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val scope = CalibrationScopeKeyV398("4", "session-lock", "SESSION_ALL", "")
        val holder = async(Dispatchers.Default) {
            pipeline.resolveCalibration(scope, listOf(points(180.0))) {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                BrakeCalibration.fallback()
            }
        }
        check(entered.await(5, TimeUnit.SECONDS))
        val waiter = async(start = CoroutineStart.UNDISPATCHED) {
            pipeline.resolveCalibration(scope, listOf(points(180.0))) {
                error("Cancelled waiter must not run the calibration callback")
            }
        }
        waiter.cancelAndJoin()
        release.countDown()
        holder.await()

        val recovered = pipeline.resolveCalibration(scope, listOf(points(180.0))) {
            error("Completed holder should have populated the cache")
        }
        assertTrue(recovered.publicationToken > 0L)
        assertEquals(1 to 0, pipeline.cacheSizes())
    }

    private fun points(speed: Double): List<TelemetryPoint> = listOf(
        point(0L, speed),
        point(270L, speed - 2.0),
        point(540L, speed - 4.0)
    )

    private fun point(timeMs: Long, speed: Double) = TelemetryPoint(
        date = Instant.EPOCH.plusMillis(timeMs),
        speed = speed,
        rpm = 9_000,
        gear = 6,
        throttle = 0.0,
        brake = false,
        drs = 0,
        accelerationX = -9.80665,
        accelerationY = 0.0
    )
}
