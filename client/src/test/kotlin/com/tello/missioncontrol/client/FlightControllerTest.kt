package com.tello.missioncontrol.client

import com.tello.missioncontrol.client.controls.FlightController
import com.tello.missioncontrol.shared.models.FlightCommand
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class FlightControllerTest {

    private val controller = FlightController()

    @Test
    fun `reconoce los comandos sin distinguir mayusculas`() {
        assertEquals(FlightCommand.TAKEOFF, controller.commandFor("takeoff"))
        assertEquals(FlightCommand.UP, controller.commandFor(" Up "))
        assertEquals(FlightCommand.CW, controller.commandFor("CW"))
        assertNull(controller.commandFor("correr"))
    }

    @Test
    fun `valida distancias y rotaciones`() {
        assertEquals(50, controller.requireValue(FlightCommand.UP, "50"))
        assertEquals(360, controller.requireValue(FlightCommand.CCW, "360"))
        assertNull(controller.requireValue(FlightCommand.TAKEOFF, null))

        assertFailsWith<ClientException> { controller.requireValue(FlightCommand.UP, "10") }
        assertFailsWith<ClientException> { controller.requireValue(FlightCommand.UP, null) }
        assertFailsWith<ClientException> { controller.requireValue(FlightCommand.CW, "0") }
        assertFailsWith<ClientException> { controller.requireValue(FlightCommand.LAND, "20") }
    }

    @Test
    fun `construye la orden con el token del turno`() {
        val order = controller.order("turn-1", "forward", "100")

        assertEquals("turn-1", order.turnToken)
        assertEquals(FlightCommand.FORWARD, order.command)
        assertEquals(100, order.value)
        assertEquals("FlightOrder(command=FORWARD, value=100)", order.toString())
    }
}
