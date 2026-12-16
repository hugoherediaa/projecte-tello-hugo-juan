package com.tello.missioncontrol.client

import com.tello.missioncontrol.client.commands.QueueService
import com.tello.missioncontrol.client.tcp.ControlChannel
import com.tello.missioncontrol.shared.models.ParticipantState
import com.tello.missioncontrol.shared.models.SessionState
import com.tello.missioncontrol.shared.protocol.MessageType
import com.tello.missioncontrol.shared.protocol.ProtocolCodec
import com.tello.missioncontrol.shared.protocol.ProtocolMessage
import com.tello.missioncontrol.shared.protocol.QueueUpdatePayload
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class QueueServiceTest {

    @Test
    fun `join y leave actualizan el estado de la cola`() = runBlocking {
        val server = ScriptedServer { message ->
            val state = when (message.type) {
                MessageType.QUEUE_LEAVE -> ParticipantState.OBSERVING
                else -> ParticipantState.WAITING
            }
            val session = SessionState(
                username = "juan",
                state = state,
                queuePosition = if (state == ParticipantState.WAITING) 2 else null,
                estimatedWaitSeconds = if (state == ParticipantState.WAITING) 120 else null,
            )

            ProtocolMessage(
                type = MessageType.QUEUE_UPDATE,
                requestId = message.requestId,
                payload = ProtocolCodec.encodePayload(QueueUpdatePayload(session)),
            )
        }.start()

        val config = config(server.port)
        val channel = ControlChannel(config)
        val service = QueueService(channel, config)

        try {
            channel.connect()

            val joined = service.join("session-token")
            assertEquals(ParticipantState.WAITING, joined.session.state)
            assertEquals(2, joined.session.queuePosition)
            assertEquals(120, joined.session.estimatedWaitSeconds)

            val left = service.leave("session-token")
            assertEquals(ParticipantState.OBSERVING, left.session.state)
            assertEquals(null, left.session.queuePosition)

            assertEquals(
                listOf(MessageType.QUEUE_JOIN, MessageType.QUEUE_LEAVE),
                server.received.map { it.type },
            )
            assertEquals("session-token", server.received.first().sessionToken)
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
