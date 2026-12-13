package com.tello.missioncontrol.client

import com.tello.missioncontrol.client.telemetry.TelemetryView
import com.tello.missioncontrol.shared.models.Telemetry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TelemetryViewTest {

    private val view = TelemetryView(maxAgeMs = 3_000L)

    @Test
    fun `formatea bateria altura temperatura y velocidad`() {
        val telemetry = sample(capturedAtEpochMs = 1_000L)

        assertEquals(
            "bat=82% altura=120cm temp=61.5C vel=12.0cm/s",
            view.format(telemetry, nowEpochMs = 1_500L),
        )
    }

    @Test
    fun `redondea temperatura y velocidad a un decimal`() {
        val telemetry = sample(
            capturedAtEpochMs = 0L,
            temperatureC = 61.55,
            speedCmS = 12.34,
        )

        assertEquals(
            "bat=82% altura=120cm temp=61.6C vel=12.3cm/s",
            view.format(telemetry, nowEpochMs = 10L),
        )
    }

    @Test
    fun `una muestra reciente no esta obsoleta`() {
        val telemetry = sample(capturedAtEpochMs = 1_000L)

        assertEquals(500L, view.ageMs(telemetry, nowEpochMs = 1_500L))
        assertFalse(view.isStale(telemetry, nowEpochMs = 1_500L))
        assertFalse(view.format(telemetry, nowEpochMs = 1_500L).contains("obsoleta"))
    }

    @Test
    fun `una muestra que supera el umbral esta obsoleta`() {
        val telemetry = sample(capturedAtEpochMs = 1_000L)

        assertEquals(3_500L, view.ageMs(telemetry, nowEpochMs = 4_500L))
        assertTrue(view.isStale(telemetry, nowEpochMs = 4_500L))
        assertTrue(
            view.format(telemetry, nowEpochMs = 4_500L)
                .endsWith("(obsoleta, 3 s)"),
        )
    }

    @Test
    fun `justo en el umbral todavia no esta obsoleta`() {
        val telemetry = sample(capturedAtEpochMs = 1_000L)

        assertEquals(3_000L, view.ageMs(telemetry, nowEpochMs = 4_000L))
        assertFalse(view.isStale(telemetry, nowEpochMs = 4_000L))
    }

    @Test
    fun `una marca de tiempo futura cuenta como recien capturada`() {
        val telemetry = sample(capturedAtEpochMs = 5_000L)

        assertEquals(0L, view.ageMs(telemetry, nowEpochMs = 4_000L))
        assertFalse(view.isStale(telemetry, nowEpochMs = 4_000L))
    }

    private fun sample(
        capturedAtEpochMs: Long,
        temperatureC: Double = 61.5,
        speedCmS: Double = 12.0,
    ) = Telemetry(
        batteryPercent = 82,
        heightCm = 120,
        temperatureC = temperatureC,
        speedCmS = speedCmS,
        capturedAtEpochMs = capturedAtEpochMs,
    )
}
