package com.tello.missioncontrol.server.udp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TelloStateTest {

    private val packet =
        "pitch:0;roll:0;yaw:0;vgx:0;vgy:0;vgz:0;templ:62;temph:64;tof:10;h:120;" +
            "bat:87;baro:23.42;time:5;agx:0.0;agy:0.0;agz:-999.0;"

    @Test
    fun `parsea un paquete de estado real`() {
        val state = TelloState.parse(packet)!!

        assertEquals(87, state.batteryPercent)
        assertEquals(120, state.heightCm)
        assertEquals(63.0, state.temperatureC)
        assertEquals(0.0, state.speedCmS)
        assertEquals(5, state.flightTimeSeconds)
    }

    @Test
    fun `calcula la velocidad con vgx vgy vgz`() {
        val state = TelloState.parse("vgx:30;vgy:40;vgz:0;bat:50;h:10;templ:40;temph:42;")!!

        assertEquals(50.0, state.speedCmS)
    }

    @Test
    fun `ignora los campos desconocidos`() {
        val state = TelloState.parse("bat:75;h:10;campo_raro:123;")!!

        assertEquals(75, state.batteryPercent)
        assertEquals(10, state.heightCm)
    }

    @Test
    fun `un paquete sin bateria se descarta`() {
        assertNull(TelloState.parse("pitch:0;roll:0;"))
    }

    @Test
    fun `un paquete vacio o basura se descarta`() {
        assertNull(TelloState.parse(""))
        assertNull(TelloState.parse("basura"))
    }

    @Test
    fun `convierte el estado al modelo compartido`() {
        val telemetry = TelloState.parse(packet)!!.toTelemetry(capturedAtEpochMs = 1234L)!!

        assertEquals(87, telemetry.batteryPercent)
        assertEquals(120, telemetry.heightCm)
        assertEquals(63.0, telemetry.temperatureC)
        assertEquals(0.0, telemetry.speedCmS)
        assertEquals(1234L, telemetry.capturedAtEpochMs)
    }

    @Test
    fun `usa cero cuando faltan altura temperatura o velocidad`() {
        val telemetry = TelloState.parse("bat:80;")!!.toTelemetry()!!

        assertEquals(80, telemetry.batteryPercent)
        assertEquals(0, telemetry.heightCm)
        assertEquals(0.0, telemetry.temperatureC)
        assertEquals(0.0, telemetry.speedCmS)
    }
}
