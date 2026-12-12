package com.tello.missioncontrol.server.telemetry

import com.tello.missioncontrol.shared.models.Telemetry
import kotlinx.coroutines.flow.MutableStateFlow
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TelemetryServiceTest {

    private val telemetry = MutableStateFlow<Telemetry?>(null)
    private val mode = MutableStateFlow(TelemetryMode.SIMULATOR)
    private val clock = MutableClock(Instant.parse("2026-01-01T00:00:00Z"))

    @Test
    fun `sin telemetria devuelve no disponible`() {
        val service = newService()

        val snapshot = service.snapshot()

        assertFalse(snapshot.available)
        assertNull(snapshot.telemetry)
        assertNull(snapshot.ageMs)
        assertEquals(TelemetryMode.SIMULATOR, snapshot.droneMode)
    }

    @Test
    fun `telemetria reciente esta disponible`() {
        telemetry.value = sample(capturedAtEpochMs = clock.millis() - 350)
        val service = newService(maxAgeMs = 5_000)

        val snapshot = service.snapshot()

        assertTrue(snapshot.available)
        assertEquals(telemetry.value, snapshot.telemetry)
        assertEquals(350L, snapshot.ageMs)
    }

    @Test
    fun `telemetria justo en el umbral sigue disponible`() {
        telemetry.value = sample(capturedAtEpochMs = clock.millis() - 5_000)
        val service = newService(maxAgeMs = 5_000)

        val snapshot = service.snapshot()

        assertTrue(snapshot.available)
        assertEquals(5_000L, snapshot.ageMs)
    }

    @Test
    fun `telemetria antigua no esta disponible pero conserva la muestra`() {
        val stale = sample(capturedAtEpochMs = clock.millis() - 12_000)
        telemetry.value = stale
        val service = newService(maxAgeMs = 5_000)

        val snapshot = service.snapshot()

        assertFalse(snapshot.available)
        assertEquals(stale, snapshot.telemetry)
        assertEquals(12_000L, snapshot.ageMs)
    }

    @Test
    fun `timestamp futuro se trata como muestra reciente`() {
        telemetry.value = sample(capturedAtEpochMs = clock.millis() + 5_000)
        val service = newService(maxAgeMs = 5_000)

        val snapshot = service.snapshot()

        assertTrue(snapshot.available)
        assertEquals(0L, snapshot.ageMs)
    }

    @Test
    fun `refleja todos los modos resueltos`() {
        val service = newService()

        TelemetryMode.entries.forEach { expected ->
            mode.value = expected
            assertEquals(expected, service.snapshot().droneMode)
        }
    }

    private fun newService(
        maxAgeMs: Long = TelemetryService.DEFAULT_MAX_AGE_MS,
    ): TelemetryService = TelemetryService(
        telemetry = telemetry,
        mode = mode,
        maxAgeMs = maxAgeMs,
        clock = clock,
    )

    private fun sample(capturedAtEpochMs: Long): Telemetry = Telemetry(
        batteryPercent = 87,
        heightCm = 100,
        temperatureC = 62.0,
        speedCmS = 0.0,
        capturedAtEpochMs = capturedAtEpochMs,
    )

    private class MutableClock(
        var instant: Instant,
    ) : Clock() {

        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = instant
    }
}
