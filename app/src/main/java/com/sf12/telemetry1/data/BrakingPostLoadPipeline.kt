package com.sf12.telemetry1.data

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.LinkedHashMap
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

data class CalibrationScopeKeyV398(
    val driverId: String,
    val sessionId: String,
    val stintId: String,
    val coastInputsDigest: String,
    val calibratorVersion: String = CALIBRATOR_VERSION_V398,
    val conditionTag: String? = null
) {
    fun deterministicId(): String =
        listOf(calibratorVersion, driverId, sessionId, stintId, conditionTag ?: "ALL", coastInputsDigest)
            .joinToString("|")
}

data class LapTelemetryInputV398(
    val driverId: String,
    val sessionId: String,
    val lapId: String,
    val samples: List<TelemetryPoint>
)

data class LapEstimateCacheKeyV398(
    val driverId: String,
    val sessionId: String,
    val lapId: String,
    val lapTelemetryDigest: String,
    val calibrationId: String,
    val calibrationProvenanceDigest: String,
    val estimatorVersion: String = ESTIMATOR_VERSION_V398
)

data class CachedCalibrationEntryV398(
    val calibrationId: String,
    val coastInputsDigest: String,
    val provenanceDigest: String,
    val scope: CalibrationScopeKeyV398,
    val calibration: BrakeCalibration,
    val auditedSampleIndices: Set<Int> = emptySet(),
    val publicationToken: Long = 0L,
    val clearEpoch: Long = 0L
)

enum class SegmentStatusV398 { SUCCESS, NUMERICAL_FAILURE }

data class BrakingSegmentMetaV398(
    val sourceStartIndex: Int,
    val sourceEndExclusive: Int,
    val status: SegmentStatusV398,
    val warning: String? = null
)

data class CachedLapBrakingEntryV398(
    val key: LapEstimateCacheKeyV398,
    val samples: List<TelemetryPoint>,
    val segments: List<BrakingSegmentMetaV398>
)

class BrakingNumericalExceptionV398(message: String, cause: Throwable? = null) :
    RuntimeException(message, cause)

/**
 * Post-load cache adapter for the existing production estimator.
 * Raw telemetry remains immutable. Calibration is resolved before lap-cache
 * lookup and its provenance digest is included in the lap key.
 *
 * Each contiguous segment is processed by the speed-only offline RTS
 * estimator. Raw telemetry remains separate from cached derived output.
 */
class BrakingPostLoadPipelineV398(
    private val estimator: Telemetry1BrakingEstimator,
    private val maxGapSeconds: Double = 2.0,
    private val maxCalibrationEntries: Int = 32,
    private val maxLapEntries: Int = 160
) {
    init {
        require(maxGapSeconds > 0.0 && maxGapSeconds <= 2.0 && maxGapSeconds.isFinite())
        require(maxCalibrationEntries > 0)
        require(maxLapEntries > 0)
    }

    private data class CalibrationCacheKey(val scope: CalibrationScopeKeyV398, val coastInputsDigest: String)

    // The monitor protects only the bounded maps and their provenance/epoch metadata.
    // No calibration fitting or RTS work is performed while holding it.
    private val cacheLock = Any()
    private val calibrationCache = object : LinkedHashMap<CalibrationCacheKey, CachedCalibrationEntryV398>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CalibrationCacheKey, CachedCalibrationEntryV398>?): Boolean =
            size > maxCalibrationEntries
    }
    private val lapCache = object : LinkedHashMap<LapEstimateCacheKeyV398, CachedLapBrakingEntryV398>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<LapEstimateCacheKeyV398, CachedLapBrakingEntryV398>?): Boolean =
            size > maxLapEntries
    }
    private val calibrationEpochs = HashMap<String, Long>()
    private val publishedCalibrationProvenance = HashMap<String, String>()
    private val publishedCalibrationTokens = HashMap<String, Long>()
    private var clearEpoch = 0L
    private var publicationTokenSequence = 0L
    private val calibrationStripes = Array(16) { Mutex() }
    private val lapStripes = Array(32) { Mutex() }

    // Lightweight aggregate diagnostics; no per-sample instrumentation or allocations.
    private val calibrationWaitNanos = AtomicLong()
    private val lapWaitNanos = AtomicLong()
    private val calibrationComputeNanos = AtomicLong()
    private val lapComputeNanos = AtomicLong()
    private val calibrationContentionEvents = AtomicLong()
    private val lapContentionEvents = AtomicLong()

    suspend fun resolveCalibration(
        scope: CalibrationScopeKeyV398,
        coastInputs: List<List<TelemetryPoint>>,
        calibrate: () -> BrakeCalibration
    ): CachedCalibrationEntryV398 {
        currentCoroutineContext().ensureActive()
        val digest = telemetryDigestV398(coastInputs.flatten())
        val resolvedScope = scope.copy(coastInputsDigest = digest)
        val cacheKey = CalibrationCacheKey(resolvedScope, digest)
        val stripe = calibrationStripes[(cacheKey.hashCode() and Int.MAX_VALUE) % calibrationStripes.size]

        while (true) {
            currentCoroutineContext().ensureActive()
            val attemptClearEpoch = synchronized(cacheLock) { clearEpoch }
            val waitStart = System.nanoTime()
            val contended = !stripe.tryLock()
            if (contended) stripe.lock()
            val acquired = System.nanoTime()
            if (contended) {
                calibrationContentionEvents.incrementAndGet()
                calibrationWaitNanos.addAndGet((acquired - waitStart).coerceAtLeast(0L))
            }
            try {
                currentCoroutineContext().ensureActive()
                val cached = synchronized(cacheLock) {
                    if (clearEpoch != attemptClearEpoch) null
                    else calibrationCache[cacheKey]?.let {
                        it.copy(auditedSampleIndices = it.auditedSampleIndices.toSet())
                    }
                }
                if (cached != null) return cached
                if (synchronized(cacheLock) { clearEpoch != attemptClearEpoch }) continue

                val computeStart = System.nanoTime()
                val calibration = calibrate()
                calibrationComputeNanos.addAndGet((System.nanoTime() - computeStart).coerceAtLeast(0L))
                validateCalibration(calibration)
                val provenance = calibrationProvenanceDigestV398(resolvedScope, calibration, emptySet())
                val candidate = CachedCalibrationEntryV398(
                    calibrationId = resolvedScope.deterministicId(),
                    coastInputsDigest = digest,
                    provenanceDigest = provenance,
                    scope = resolvedScope,
                    calibration = calibration.copy(),
                    auditedSampleIndices = emptySet(),
                    clearEpoch = attemptClearEpoch
                )
                currentCoroutineContext().ensureActive()
                val published = synchronized(cacheLock) {
                    if (clearEpoch != attemptClearEpoch) null
                    else {
                        check(publicationTokenSequence < Long.MAX_VALUE) {
                            "Calibration publication token exhausted"
                        }
                        val token = ++publicationTokenSequence
                        val entry = candidate.copy(publicationToken = token)
                        calibrationCache[cacheKey] = entry
                        publishedCalibrationProvenance[entry.calibrationId] = entry.provenanceDigest
                        publishedCalibrationTokens[entry.calibrationId] = token
                        entry
                    }
                }
                if (published != null) {
                    return published.copy(auditedSampleIndices = published.auditedSampleIndices.toSet())
                }
            } finally {
                stripe.unlock()
            }
        }
    }

    suspend fun estimateLap(
        input: LapTelemetryInputV398,
        calibration: CachedCalibrationEntryV398
    ): CachedLapBrakingEntryV398 {
        currentCoroutineContext().ensureActive()
        require(input.driverId.isNotBlank() && input.sessionId.isNotBlank() && input.lapId.isNotBlank())
        require(calibration.calibrationId.isNotBlank())
        require(calibration.provenanceDigest.isNotBlank())
        require(calibration.calibrationId == calibration.scope.deterministicId())
        require(calibration.coastInputsDigest == calibration.scope.coastInputsDigest)
        require(calibration.scope.driverId.isNotBlank() && calibration.scope.sessionId.isNotBlank())
        require(calibration.scope.stintId.isNotBlank())
        require(calibration.auditedSampleIndices.all { it >= 0 })
        require(
            calibration.provenanceDigest == calibrationProvenanceDigestV398(
                calibration.scope, calibration.calibration, calibration.auditedSampleIndices
            )
        )

        val rawSnapshot = input.samples.toList()
        val id = calibration.calibrationId
        // Snapshot clear, publication and lap-invalidation generations atomically.
        // Legacy caller-supplied entries may register once; pipeline entries must match
        // the exact publication token that produced them.
        val snapshot = synchronized(cacheLock) {
            if (calibration.clearEpoch != clearEpoch) {
                null
            } else {
                if (publishedCalibrationProvenance[id] == null && calibration.publicationToken == 0L) {
                    check(publicationTokenSequence < Long.MAX_VALUE) {
                        "Calibration publication token exhausted"
                    }
                    val token = ++publicationTokenSequence
                    publishedCalibrationProvenance[id] = calibration.provenanceDigest
                    publishedCalibrationTokens[id] = token
                }
                val currentToken = publishedCalibrationTokens[id]
                val matchesPublication = publishedCalibrationProvenance[id] == calibration.provenanceDigest &&
                    currentToken != null &&
                    (calibration.publicationToken == 0L || calibration.publicationToken == currentToken)
                // Preserve legacy externally supplied entries: a provenance conflict is
                // computed uncached, while a stale pipeline-issued token is rejected.
                if (calibration.publicationToken != 0L && !matchesPublication) null
                else Triple(clearEpoch, calibrationEpochs[id] ?: 0L, currentToken ?: 0L)
            }
        } ?: throw IllegalStateException("Calibration is stale or was invalidated by a pipeline clear")

        val key = LapEstimateCacheKeyV398(
            driverId = input.driverId,
            sessionId = input.sessionId,
            lapId = input.lapId,
            lapTelemetryDigest = telemetryDigestV398(rawSnapshot),
            calibrationId = id,
            calibrationProvenanceDigest = calibration.provenanceDigest,
            estimatorVersion = ESTIMATOR_VERSION_V398 + "-gap-" + maxGapSeconds.toBits().toString()
        )
        val stripe = lapStripes[(key.hashCode() and Int.MAX_VALUE) % lapStripes.size]
        val waitStart = System.nanoTime()
        val contended = !stripe.tryLock()
        if (contended) stripe.lock()
        val acquired = System.nanoTime()
        if (contended) {
            lapContentionEvents.incrementAndGet()
            lapWaitNanos.addAndGet((acquired - waitStart).coerceAtLeast(0L))
        }
        try {
            currentCoroutineContext().ensureActive()
            synchronized(cacheLock) {
                if (clearEpoch == snapshot.first &&
                    publishedCalibrationProvenance[id] == calibration.provenanceDigest &&
                    publishedCalibrationTokens[id] == snapshot.third &&
                    (calibrationEpochs[id] ?: 0L) == snapshot.second) {
                    lapCache[key]?.let {
                        return it.copy(samples = it.samples.toList(), segments = it.segments.toList())
                    }
                }
            }

            val computeStart = System.nanoTime()
            val estimated = rawSnapshot.toMutableList()
            val metadata = ArrayList<BrakingSegmentMetaV398>()
            for ((start, endExclusive) in splitOnDiscontinuitiesV398(rawSnapshot, maxGapSeconds)) {
                currentCoroutineContext().ensureActive()
                val segment = rawSnapshot.subList(start, endExclusive)
                try {
                    val result = estimator.estimateLapRts(segment, calibration.calibration)
                    if (result.size != segment.size || result.any { point ->
                        listOfNotNull(
                            point.residualDecelerationG,
                            point.brakingUtilisationPct,
                            point.brakingConfidencePct,
                            point.brakingContributionUncertaintyG
                        ).any { !it.isFinite() }
                    }) {
                        throw BrakingNumericalExceptionV398("Estimator returned invalid segment output")
                    }
                    for (offset in result.indices) estimated[start + offset] = result[offset]
                    metadata += BrakingSegmentMetaV398(start, endExclusive, SegmentStatusV398.SUCCESS)
                } catch (failure: BrakingNumericalExceptionV398) {
                    // Programming and contract exceptions are deliberately not swallowed.
                    metadata += BrakingSegmentMetaV398(
                        start, endExclusive, SegmentStatusV398.NUMERICAL_FAILURE,
                        failure.message ?: "Numerical estimation failure"
                    )
                }
            }
            lapComputeNanos.addAndGet((System.nanoTime() - computeStart).coerceAtLeast(0L))

            val entry = CachedLapBrakingEntryV398(key, estimated.toList(), metadata.toList())
            currentCoroutineContext().ensureActive()
            val commitState = synchronized(cacheLock) {
                val sameClear = clearEpoch == snapshot.first
                val samePublication = publishedCalibrationProvenance[id] == calibration.provenanceDigest &&
                    publishedCalibrationTokens[id] == snapshot.third
                val sameInvalidation = (calibrationEpochs[id] ?: 0L) == snapshot.second
                if (sameClear && samePublication && sameInvalidation) lapCache[key] = entry
                Triple(sameClear, samePublication, sameInvalidation)
            }
            if (!commitState.first) {
                throw IllegalStateException("Pipeline was cleared during lap estimation")
            }
            if (!commitState.second && calibration.publicationToken != 0L) {
                throw IllegalStateException("Calibration publication changed during lap estimation")
            }
            return entry.copy(samples = entry.samples.toList(), segments = entry.segments.toList())
        } finally {
            stripe.unlock()
        }
    }

    fun invalidateLapEstimatesForCalibration(calibrationId: String) {
        synchronized(cacheLock) {
            calibrationEpochs[calibrationId] = (calibrationEpochs[calibrationId] ?: 0L) + 1L
            val iterator = lapCache.keys.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().calibrationId == calibrationId) iterator.remove()
            }
        }
    }

    fun clear() {
        synchronized(cacheLock) {
            check(clearEpoch < Long.MAX_VALUE) { "Pipeline clear generation exhausted" }
            clearEpoch++
            calibrationCache.clear()
            lapCache.clear()
            calibrationEpochs.clear()
            publishedCalibrationProvenance.clear()
            publishedCalibrationTokens.clear()
        }
    }

    fun cacheSizes(): Pair<Int, Int> = synchronized(cacheLock) {
        calibrationCache.size to lapCache.size
    }

    data class PerformanceSnapshot(
        val calibrationWaitNanos: Long,
        val lapWaitNanos: Long,
        val calibrationComputeNanos: Long,
        val lapComputeNanos: Long,
        val calibrationContentionEvents: Long,
        val lapContentionEvents: Long
    )

    fun performanceSnapshot(): PerformanceSnapshot = synchronized(cacheLock) {
        PerformanceSnapshot(
            calibrationWaitNanos.get(), lapWaitNanos.get(),
            calibrationComputeNanos.get(), lapComputeNanos.get(),
            calibrationContentionEvents.get(), lapContentionEvents.get()
        )
    }

    private fun validateCalibration(value: BrakeCalibration) {
        require(value.c0.isFinite() && value.c2.isFinite())
        require(value.rpmCoefficientG.isFinite() && value.gearCoefficientG.isFinite())
        require(value.drsCoefficientG.isFinite())
        require(value.coastSampleCount >= 0 && value.contributingLapCount >= 0)
        require(value.contributingLapCount <= value.coastSampleCount || value.coastSampleCount == 0)
    }
}

/** Returns start-inclusive/end-exclusive ranges and preserves every sample. */
internal fun splitOnDiscontinuitiesV398(
    samples: List<TelemetryPoint>,
    maxGapSeconds: Double
): List<Pair<Int, Int>> {
    if (samples.isEmpty()) return emptyList()
    require(maxGapSeconds > 0.0 && maxGapSeconds.isFinite())
    val ranges = ArrayList<Pair<Int, Int>>()
    var start = 0
    for (index in 1 until samples.size) {
        val dt = (samples[index].date.toEpochMilli() - samples[index - 1].date.toEpochMilli()) / 1_000.0
        if (!dt.isFinite() || dt <= 0.0 || dt > maxGapSeconds) {
            ranges += start to index
            start = index
        }
    }
    ranges += start to samples.size
    return ranges
}

internal fun telemetryDigestV398(samples: List<TelemetryPoint>): String {
    val md = MessageDigest.getInstance("SHA-256")
    updateUtf8FrameV398(md, TELEMETRY_DIGEST_SCHEMA_V1)
    updateIntV398(md, samples.size)
    for (point in samples) {
        updateLongV398(md, point.date.toEpochMilli())
        updateDoubleV398(md, point.speed)
        updateIntV398(md, point.rpm)
        updateIntV398(md, point.gear)
        updateDoubleV398(md, point.throttle)
        updateIntV398(md, if (point.brake) 1 else 0)
        updateIntV398(md, point.drs)
        updateNullableDoubleV398(md, point.accelerationY)
    }
    return md.digest().toHexV398()
}

internal fun calibrationProvenanceDigestV398(
    key: CalibrationScopeKeyV398,
    calibration: BrakeCalibration,
    auditedSampleIndices: Set<Int>
): String {
    val md = MessageDigest.getInstance("SHA-256")
    updateUtf8FrameV398(md, CALIBRATION_PROVENANCE_SCHEMA_V1)
    // Frame each identity field independently; never hash deterministicId().
    updateUtf8FrameV398(md, key.calibratorVersion)
    updateUtf8FrameV398(md, key.driverId)
    updateUtf8FrameV398(md, key.sessionId)
    updateUtf8FrameV398(md, key.stintId)
    updateNullableUtf8FrameV398(md, key.conditionTag)
    updateUtf8FrameV398(md, key.coastInputsDigest)
    updateDoubleV398(md, calibration.c0)
    updateDoubleV398(md, calibration.c2)
    updateDoubleV398(md, calibration.rpmCoefficientG)
    updateDoubleV398(md, calibration.gearCoefficientG)
    updateDoubleV398(md, calibration.drsCoefficientG)
    updateIntV398(md, calibration.coastSampleCount)
    updateIntV398(md, calibration.contributingLapCount)
    updateIntV398(md, if (calibration.isCalibrated) 1 else 0)
    updateIntV398(md, auditedSampleIndices.size)
    auditedSampleIndices.toSortedSet().forEach { updateIntV398(md, it) }
    return md.digest().toHexV398()
}

private fun updateUtf8FrameV398(md: MessageDigest, value: String) {
    val bytes = value.toByteArray(Charsets.UTF_8)
    updateIntV398(md, bytes.size)
    md.update(bytes)
}

private fun updateNullableUtf8FrameV398(md: MessageDigest, value: String?) {
    if (value == null) updateIntV398(md, -1) else updateUtf8FrameV398(md, value)
}

private fun updateNullableDoubleV398(md: MessageDigest, value: Double?) {
    if (value == null) {
        updateIntV398(md, 0)
    } else {
        updateIntV398(md, 1)
        updateDoubleV398(md, value)
    }
}

private fun updateIntV398(md: MessageDigest, value: Int) {
    md.update(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(value).array())
}

private fun updateLongV398(md: MessageDigest, value: Long) {
    md.update(ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(value).array())
}

private fun updateDoubleV398(md: MessageDigest, value: Double) {
    updateLongV398(md, value.toBits())
}

private fun ByteArray.toHexV398(): String = joinToString("") { "%02x".format(it) }

private const val CALIBRATOR_VERSION_V398 = "v3.9.8-rts-cal-drs-aero-v2"
private const val ESTIMATOR_VERSION_V398 = "v3.9.8-rts-postload"
private const val CALIBRATION_PROVENANCE_SCHEMA_V1 = "telemetry1-calibration-provenance-v1"
private const val TELEMETRY_DIGEST_SCHEMA_V1 = "telemetry1-telemetry-digest-v2-speed-only-rts"
