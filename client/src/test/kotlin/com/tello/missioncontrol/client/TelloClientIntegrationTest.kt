package com.tello.missioncontrol.client

import com.tello.missioncontrol.shared.models.ErrorCode
import com.tello.missioncontrol.shared.models.FlightCommand
import com.tello.missioncontrol.shared.models.FlightOrder
import com.tello.missioncontrol.shared.models.ParticipantState
import com.tello.missioncontrol.shared.protocol.TurnEndReason
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TelloClientIntegrationTest {

    @Test
    fun `flujo completo login cola turno orden y liberacion`() = runBlocking {
        val server = FakeControlServer(turnDelayMs = 50).start()
        val client = TelloClient(config(server.port))

        try {
            client.connect()
            assertTrue(client.state.value.connected)

            val auth = client.login("juan", "secreto")
            assertEquals("juan", auth.username)
            assertTrue(client.isAuthenticated)

            val joined = client.joinQueue()
            assertEquals(ParticipantState.WAITING, joined.session.state)

            val piloting = withTimeout(5_000) {
                client.state.first { it.turnToken != null }
            }
            assertEquals(ParticipantState.PILOTING, piloting.participantState)
            assertTrue(client.state.value.isPiloting)

            val remaining = assertNotNull(piloting.turnSecondsRemaining)
            assertTrue(remaining in 1..60)

            val result = client.sendOrder("takeoff")
            assertTrue(result.accepted)
            assertEquals(FlightCommand.TAKEOFF, result.command)

            val ended = client.releaseTurn()
            assertEquals(TurnEndReason.RELEASED, ended?.reason)

            withTimeout(2_000) {
                client.state.first { it.turnToken == null }
            }
            assertEquals(ParticipantState.OBSERVING, client.state.value.participantState)
            assertNull(client.state.value.turnSecondsRemaining)
        } finally {
            client.close()
            server.close()
        }
    }

    @Test
    fun `la cuenta atras del turno avanza mientras se pilota`() = runBlocking {
        val server = FakeControlServer(turnDelayMs = 10).start()
        val client = TelloClient(config(server.port))

        try {
            client.connect()
            client.login("juan", "secreto")
            client.joinQueue()

            val piloting = withTimeout(5_000) {
                client.state.first { it.turnToken != null && it.turnSecondsRemaining != null }
            }
            val first = assertNotNull(piloting.turnSecondsRemaining)

            val next = withTimeout(3_000) {
                client.state.first {
                    it.turnToken != null &&
                        it.turnSecondsRemaining != null &&
                        it.turnSecondsRemaining != first
                }
            }

            assertTrue(assertNotNull(next.turnSecondsRemaining) < first)
        } finally {
            client.close()
            server.close()
        }
    }

    @Test
    fun `recibe telemetria del servidor`() = runBlocking {
        val server = FakeControlServer().start()
        val client = TelloClient(config(server.port))

        try {
            client.connect()
            client.login("juan", "secreto")

            val telemetry = withTimeout(3_000) {
                client.telemetry.first { it != null }
            }

            val sample = assertNotNull(telemetry)
            assertTrue(sample.batteryPercent in 0..100)
            assertEquals(sample, client.state.value.telemetry)
        } finally {
            client.close()
            server.close()
        }
    }

    @Test
    fun `la telemetria solo llega tras el login`() = runBlocking {
        val server = FakeControlServer(telemetryIntervalMs = 50).start()
        val client = TelloClient(config(server.port))

        try {
            client.connect()
            delay(300)
            assertNull(client.telemetry.value)

            client.login("juan", "secreto")
            withTimeout(2_000) {
                client.telemetry.first { it != null }
            }
        } finally {
            client.close()
            server.close()
        }
    }

    @Test
    fun `login invalido lanza server error`() = runBlocking {
        val server = FakeControlServer().start()
        val client = TelloClient(config(server.port))

        try {
            client.connect()

            val exception = assertFailsWith<ServerErrorException> {
                client.login("juan", "mal")
            }

            assertEquals(ErrorCode.INVALID_CREDENTIALS, exception.error.code)
            assertFalse(client.isAuthenticated)
        } finally {
            client.close()
            server.close()
        }
    }

    @Test
    fun `orden sin turno se rechaza con not your turn`() = runBlocking {
        val server = FakeControlServer(autoGrantTurn = false).start()
        val client = TelloClient(config(server.port))

        try {
            client.connect()
            client.login("juan", "secreto")

            val exception = assertFailsWith<ServerErrorException> {
                client.sendOrder(FlightOrder("token-inventado", FlightCommand.TAKEOFF))
            }

            assertEquals(ErrorCode.NOT_YOUR_TURN, exception.error.code)
        } finally {
            client.close()
            server.close()
        }
    }

    @Test
    fun `salir de la cola deja al usuario observando`() = runBlocking {
        val server = FakeControlServer(autoGrantTurn = false).start()
        val client = TelloClient(config(server.port))

        try {
            client.connect()
            client.login("juan", "secreto")

            val joined = client.joinQueue()
            assertEquals(ParticipantState.WAITING, joined.session.state)

            val left = client.leaveQueue()
            assertEquals(ParticipantState.OBSERVING, left.session.state)
            assertEquals(null, client.state.value.queuePosition)
        } finally {
            client.close()
            server.close()
        }
    }

    @Test
    fun `desconectar libera el turno y cierra el estado`() = runBlocking {
        val server = FakeControlServer(turnDelayMs = 50).start()
        val client = TelloClient(config(server.port))

        try {
            client.connect()
            client.login("juan", "secreto")
            client.joinQueue()

            withTimeout(5_000) {
                client.state.first { it.turnToken != null }
            }

            client.disconnect()

            assertFalse(client.state.value.connected)
            assertEquals(ParticipantState.DISCONNECTED, client.state.value.participantState)

            withTimeout(2_000) {
                while (server.received.none { it.type == com.tello.missioncontrol.shared.protocol.MessageType.TURN_RELEASE }) {
                    kotlinx.coroutines.delay(10)
                }
            }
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
