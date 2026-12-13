package com.tello.missioncontrol.server.udp

import com.tello.missioncontrol.shared.models.FlightCommand
import com.tello.missioncontrol.shared.models.FlightOrder
import com.tello.missioncontrol.shared.models.FlightResult
import com.tello.missioncontrol.shared.models.Telemetry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DroneSafetyTest {

    @Test
    fun `no aterriza si no hay telemetria`() = runBlocking {
        val controller = FakeDroneController(null)
        val safety = DroneSafety(controller)

        assertNull(safety.landIfFlying())
        assertTrue(controller.orders.isEmpty())
    }

    @Test
    fun `no aterriza si la altura es cero`() = runBlocking {
        val controller = FakeDroneController(telemetry(heightCm = 0))
        val safety = DroneSafety(controller)

        assertNull(safety.landIfFlying())
        assertTrue(controller.orders.isEmpty())
    }

    @Test
    fun `aterriza si el dron esta en vuelo`() = runBlocking {
        val controller = FakeDroneController(telemetry(heightCm = 100))
        val safety = DroneSafety(controller)

        val result = safety.landIfFlying()

        assertEquals(FlightCommand.LAND, controller.orders.single().command)
        assertNotNull(result)
        assertTrue(result.accepted)
    }

    @Test
    fun `un error del dron no se propaga`() = runBlocking {
        val controller = FakeDroneController(telemetry(heightCm = 100)).apply {
            error = IllegalStateException("dron no disponible")
        }
        val safety = DroneSafety(controller)

        assertNull(safety.landIfFlying())
        assertEquals(FlightCommand.LAND, controller.orders.single().command)
    }

    private fun telemetry(heightCm: Int): Telemetry = Telemetry(
        batteryPercent = 80,
        heightCm = heightCm,
        temperatureC = 60.0,
        speedCmS = 0.0,
        capturedAtEpochMs = 1L,
    )

    private class FakeDroneController(initialTelemetry: Telemetry?) : DroneController {

        private val state = MutableStateFlow(initialTelemetry)
        override val telemetry: StateFlow<Telemetry?> = state.asStateFlow()

        val orders = mutableListOf<FlightOrder>()
        var error: Exception? = null

        override suspend fun connect() = Unit

        override suspend fun execute(order: FlightOrder): FlightResult {
            orders += order
            error?.let { throw it }

            return FlightResult(
                accepted = true,
                command = order.command,
                droneResponse = "ok",
                executedAtEpochMs = 2L,
            )
        }

        override fun close() = Unit
    }
}
