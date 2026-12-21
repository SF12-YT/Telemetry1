package com.sf12.telemetry1.data

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RaceControlFlagTest {
    private val t0 = Instant.parse("2025-03-16T04:00:00Z")

    private fun event(
        seconds: Long,
        flag: String,
        scope: String,
        sector: Int? = null,
        driver: Int? = null
    ) = RaceControlEvent(
        date = t0.plusSeconds(seconds),
        flag = flag,
        scope = scope,
        sector = sector,
        driverNumber = driver,
        category = "Flag",
        message = flag
    )

    @Test
    fun timezoneFreeArchiveLapStartIsParsedAsUtc() {
        val repository = TelemetryRepository()

        assertEquals(
            Instant.parse("2025-05-18T13:41:30.037Z"),
            repository.parseInstant("2025-05-18T13:41:30.037000000")
        )
        assertEquals(
            Instant.parse("2025-05-18T13:41:30.037Z"),
            repository.parseInstant("2025-05-18T13:41:30.037Z")
        )
    }

    @Test
    fun telemetrySamplesUseLapRelativeTimeWithoutSubtractingSessionClock() {
        val lapStart = Instant.parse("2025-05-18T13:41:30.037Z")

        assertEquals(lapStart, telemetrySampleDate(lapStart, 0.0))
        assertEquals(lapStart.plusMillis(92_728), telemetrySampleDate(lapStart, 92.728))
    }

    @Test
    fun marshalSectorParserAcceptsOpenF1IdsBeyondTimingSectors() {
        val repository = TelemetryRepository()

        assertEquals(1, repository.parseRaceControlSector(1))
        assertEquals(8, repository.parseRaceControlSector(8))
        assertEquals(9, repository.parseRaceControlSector(9))
        assertNull(repository.parseRaceControlSector(0))
        assertNull(repository.parseRaceControlSector(-1))
    }

    @Test
    fun safetyCarAndVirtualSafetyCarStatesRemainDistinct() {
        val repository = TelemetryRepository()

        assertEquals("VSC", repository.inferRaceControlFlag("", "SafetyCar", "VIRTUAL SAFETY CAR DEPLOYED"))
        assertEquals("SC", repository.inferRaceControlFlag("", "SafetyCar", "SAFETY CAR DEPLOYED"))
        assertEquals("VSC", repository.inferRaceControlFlag("YELLOW", "SafetyCar", "VIRTUAL SAFETY CAR DEPLOYED"))
        assertEquals("SC", repository.inferRaceControlFlag("YELLOW", "SafetyCar", "SAFETY CAR DEPLOYED"))
        assertEquals("VSC", repository.inferRaceControlFlag("VSC", "Flag", ""))
        assertEquals("SC", repository.inferRaceControlFlag("SC", "Flag", ""))
        assertEquals("YELLOW", repository.inferRaceControlFlag("YELLOW", "Flag", "Sector 2"))
    }

    @Test
    fun scAndVscAreSelectedAtTheirPlaybackTimesAndClearToGreen() {
        val events = listOf(
            event(5, "VSC", "Track"),
            event(12, "CLEAR", "Track"),
            event(20, "SC", "Track"),
            event(30, "GREEN", "Track")
        )

        assertNull(activeRaceControlFlag(events, t0.plusSeconds(4), 4, 1))
        assertEquals("VSC", activeRaceControlFlag(events, t0.plusSeconds(8), 4, 1)?.flag)
        assertEquals("GREEN", activeRaceControlFlag(events, t0.plusSeconds(15), 4, 1, defaultGreen = true)?.flag)
        assertEquals("SC", activeRaceControlFlag(events, t0.plusSeconds(25), 4, 1)?.flag)
        assertEquals("GREEN", activeRaceControlFlag(events, t0.plusSeconds(35), 4, 1)?.flag)
    }

    @Test
    fun blueNotificationCanOverrideGreenButNotYellow() {
        val events = listOf(
            event(5, "BLUE", "Driver", driver = 77),
            event(6, "GREEN", "Track"),
            event(10, "YELLOW", "Track")
        )

        assertEquals("BLUE", activeRaceControlFlag(events.take(2), t0.plusSeconds(8), 77, 1)?.flag)
        assertEquals("YELLOW", activeRaceControlFlag(events, t0.plusSeconds(12), 77, 1)?.flag)
    }

    @Test
    fun activeRaceDefaultsToGreenUntilAnEventOverridesIt() {
        val events = listOf(event(5, "YELLOW", "Track"), event(12, "CLEAR", "Track"))

        assertEquals("GREEN", activeRaceControlFlag(emptyList(), t0, 4, 1, defaultGreen = true)?.flag)
        assertEquals("YELLOW", activeRaceControlFlag(events, t0.plusSeconds(8), 4, 1, defaultGreen = true)?.flag)
        assertEquals("GREEN", activeRaceControlFlag(events, t0.plusSeconds(15), 4, 1, defaultGreen = true)?.flag)
        assertNull(activeRaceControlFlag(emptyList(), t0, 4, 1, defaultGreen = false))
    }

    @Test
    fun blueFlagNotificationExpiresAndDoesNotAffectOtherDrivers() {
        val events = listOf(event(5, "BLUE", "Driver", driver = 77))

        assertEquals("BLUE", activeRaceControlFlag(events, t0.plusSeconds(10), 77, 1)?.flag)
        assertNull(activeRaceControlFlag(events, t0.plusSeconds(21), 77, 1))
        assertNull(activeRaceControlFlag(events, t0.plusSeconds(10), 23, 1))
    }

    @Test
    fun globalYellowOverridesBlueAndClearRestoresDefaultGreen() {
        val events = listOf(
            event(5, "BLUE", "Driver", driver = 77),
            event(6, "YELLOW", "Track"),
            event(10, "CLEAR", "Track")
        )

        assertEquals("YELLOW", activeRaceControlFlag(events, t0.plusSeconds(8), 77, 1, defaultGreen = true)?.flag)
        assertEquals("BLUE", activeRaceControlFlag(events, t0.plusSeconds(12), 77, 1, defaultGreen = true)?.flag)
        assertEquals("GREEN", activeRaceControlFlag(events, t0.plusSeconds(30), 77, 1, defaultGreen = true)?.flag)
    }

    @Test
    fun playbackTimeControlsWhichFlagIsVisible() {
        val events = listOf(
            event(5, "YELLOW", "Track"),
            event(12, "GREEN", "Track")
        )

        assertNull(activeRaceControlFlag(events, t0.plusSeconds(4), 4, 1))
        assertEquals("YELLOW", activeRaceControlFlag(events, t0.plusSeconds(8), 4, 1)?.flag)
        assertEquals("GREEN", activeRaceControlFlag(events, t0.plusSeconds(15), 4, 1)?.flag)
    }

    @Test
    fun blueFlagIsLimitedToTheNamedDriver() {
        val events = listOf(event(5, "BLUE", "Driver", driver = 44))

        assertEquals("BLUE", activeRaceControlFlag(events, t0.plusSeconds(8), 44, 1)?.flag)
        assertNull(activeRaceControlFlag(events, t0.plusSeconds(8), 16, 1))
    }

    @Test
    fun redFlagOverridesDriverSpecificBlueFlag() {
        val events = listOf(
            event(5, "BLUE", "Driver", driver = 44),
            event(6, "RED", "Track")
        )

        assertEquals("RED", activeRaceControlFlag(events, t0.plusSeconds(8), 44, 1)?.flag)
    }

    @Test
    fun marshalSectorYellowIsNotComparedWithLapTimingSectorAndClears() {
        val events = listOf(
            event(5, "YELLOW", "Sector", sector = 8),
            event(10, "CLEAR", "Sector", sector = 8)
        )

        // OpenF1 marshal-sector IDs (e.g. 8) are unrelated to timing sectors (1..3).
        assertEquals("YELLOW", activeRaceControlFlag(events, t0.plusSeconds(8), 4, 1)?.flag)
        assertEquals("YELLOW", activeRaceControlFlag(events, t0.plusSeconds(8), 4, 3)?.flag)
        assertNull(activeRaceControlFlag(events, t0.plusSeconds(12), 4, 1))
    }
    @Test
    fun blackAndWhiteDriverWarningExpiresAndDoesNotBecomeGlobalState() {
        val events = listOf(event(5, "BLACK AND WHITE", "Driver", driver = 30))

        assertEquals("BLACK AND WHITE", activeRaceControlFlag(events, t0.plusSeconds(8), 30, 1)?.flag)
        assertNull(activeRaceControlFlag(events, t0.plusSeconds(8), 23, 1))
        assertNull(activeRaceControlFlag(events, t0.plusSeconds(21), 30, 1))
    }

    @Test
    fun trackScopedBlackAndWhiteWarningIsBrieflyGlobalThenExpires() {
        val events = listOf(event(5, "BLACK AND WHITE", "Track"))

        assertEquals("BLACK AND WHITE", activeRaceControlFlag(events, t0.plusSeconds(8), 30, 1)?.flag)
        assertEquals("BLACK AND WHITE", activeRaceControlFlag(events, t0.plusSeconds(8), 23, 1)?.flag)
        assertNull(activeRaceControlFlag(events, t0.plusSeconds(21), 30, 1))
    }

}
