package com.tello.missioncontrol.client

import com.tello.missioncontrol.client.controls.ControlGate
import com.tello.missioncontrol.client.controls.ControlState
import com.tello.missioncontrol.client.ui.FlightControlPanel
import com.tello.missioncontrol.shared.models.FlightCommand
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Flujo de la Fase 5 contra el servidor falso: estado, telemetria y controles. */
class Phase5FlowIntegrationTest {

    private val gate = ControlGate()
    private val panel = FlightControlPanel()

    @Test
    fun `flujo completo con telemetria y controles`() = runBlocking {
        val server = FakeControlServer(
            turnDelayMs = 50,
            telemetryIntervalMs = 50,
        ).start()
        val client = TelloClient(config(server.port))

        try {
            client.connect()
            assertEquals(ControlState.NOT_AUTHENTICATED, gate.state(client.state.value))
            assertFalse(gate.isEnabled(client.state.value))

            client.login("juan", "secreto")
            assertEquals(ControlState.NOT_PILOTING, gate.state(client.state.value))

            client.joinQueue()
            assertEquals(ControlState.NOT_PILOTING, gate.state(client.state.value))

            val piloting = withTimeout(5_000) {
                client.state.first { it.turnToken != null && it.turnSecondsRemaining != null }
            }
            assertTrue(piloting.isPiloting)
            assertTrue(gate.isEnabled(piloting))
            val seconds = assertNotNull(piloting.turnSecondsRemaining)
            assertTrue(seconds in 1..60)

            val telemetry = assertNotNull(
                withTimeout(3_000) {
                    client.state.first { it.telemetry != null }
                }.telemetry,
            )
            assertTrue(telemetry.batteryPercent in 0..100)

            val result = client.sendOrder("up", "50")
            assertTrue(result.accepted)
            assertEquals(FlightCommand.UP, result.command)

            val text = panel.render(client.state.value)
            assertTrue(text.contains("Estado      : PILOTING"), text)
            assertTrue(
                text.lines().any { line ->
                    line.startsWith("Turno") && line.contains("juan, quedan")
                },
                text,
            )
            assertTrue(text.contains("Telemetria  : bat="), text)
            assertTrue(text.contains("Ultima orden: UP aceptada (ok)"), text)

            client.releaseTurn()
            val released = withTimeout(2_000) {
                client.state.first { it.turnToken == null }
            }
            assertEquals(ControlState.NOT_PILOTING, gate.state(released))
            assertFalse(gate.isEnabled(released))
            assertEquals(null, released.turnSecondsRemaining)
        } finally {
            client.close()
            server.close()
        }
    }

    private fun config(port: Int): ClientConfig = ClientConfig(
        serverHost = "127.0.0.1",
        serverPort = port,
        tlsEnabled = false,
        requestTimeoutMs = 2_000,
        flightTimeoutMs = 4_000,
        heartbeatIntervalSeconds = 30,
    )
}
