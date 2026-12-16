package com.tello.missioncontrol.client

import com.tello.missioncontrol.client.commands.FlightService
import com.tello.missioncontrol.client.tcp.ControlChannel
import com.tello.missioncontrol.shared.models.FlightCommand
import com.tello.missioncontrol.shared.models.FlightOrder
import com.tello.missioncontrol.shared.models.FlightResult
import com.tello.missioncontrol.shared.protocol.MessageType
import com.tello.missioncontrol.shared.protocol.ProtocolCodec
import com.tello.missioncontrol.shared.protocol.ProtocolMessage
import com.tello.missioncontrol.shared.protocol.TurnEndReason
import com.tello.missioncontrol.shared.protocol.TurnEndedPayload
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FlightServiceTest {

    @Test
    fun `envia la orden con el token y libera el turno`() = runBlocking {
        val server = ScriptedServer { message ->
            when (message.type) {
                MessageType.FLIGHT_ORDER -> {
                    val order = ProtocolCodec.decodePayload<FlightOrder>(message)
                    ProtocolMessage(
                        type = MessageType.FLIGHT_RESULT,
                        requestId = message.requestId,
                        payload = ProtocolCodec.encodePayload(
                            FlightResult(
                                accepted = true,
                                command = order.command,
                                droneResponse = "ok",
                                error = null,
                                executedAtEpochMs = 1L,
                            ),
                        ),
                    )
                }

                MessageType.TURN_RELEASE -> ProtocolMessage(
                    type = MessageType.TURN_ENDED,
                    requestId = message.requestId,
                    payload = ProtocolCodec.encodePayload(
                        TurnEndedPayload(TurnEndReason.RELEASED),
                    ),
                )

                else -> null
            }
        }.start()

        val config = config(server.port)
        val channel = ControlChannel(config)
        val service = FlightService(channel, config)

        try {
            channel.connect()

            val result = service.sendOrder(
                sessionToken = "session-token",
                order = FlightOrder("turn-1", FlightCommand.TAKEOFF),
            )
            assertTrue(result.accepted)
            assertEquals(FlightCommand.TAKEOFF, result.command)

            val ended = service.releaseTurn("session-token", "turn-1")
            assertEquals(TurnEndReason.RELEASED, ended?.reason)

            val sent = server.received
            assertEquals(
                listOf(MessageType.FLIGHT_ORDER, MessageType.TURN_RELEASE),
                sent.map { it.type },
            )
            assertEquals(
                "turn-1",
                ProtocolCodec.decodePayload<FlightOrder>(sent.first()).turnToken,
            )
            assertEquals("session-token", sent.first().sessionToken)
        } finally {
            channel.close()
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
