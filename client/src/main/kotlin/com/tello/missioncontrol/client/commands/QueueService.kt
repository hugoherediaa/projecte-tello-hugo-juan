package com.tello.missioncontrol.client.commands

import com.tello.missioncontrol.client.ClientConfig
import com.tello.missioncontrol.client.ClientException
import com.tello.missioncontrol.client.tcp.ControlChannel
import com.tello.missioncontrol.shared.protocol.MessageType
import com.tello.missioncontrol.shared.protocol.ProtocolCodec
import com.tello.missioncontrol.shared.protocol.QueueUpdatePayload
import kotlinx.serialization.json.JsonObject

/** Solicitudes de entrada, salida y consulta de la cola FIFO. */
class QueueService(
    private val channel: ControlChannel,
    private val config: ClientConfig,
) {

    suspend fun join(sessionToken: String): QueueUpdatePayload =
        update(MessageType.QUEUE_JOIN, sessionToken)

    suspend fun leave(sessionToken: String): QueueUpdatePayload =
        update(MessageType.QUEUE_LEAVE, sessionToken)

    suspend fun status(sessionToken: String): QueueUpdatePayload =
        update(MessageType.QUEUE_STATUS, sessionToken)

    private suspend fun update(
        type: MessageType,
        sessionToken: String,
    ): QueueUpdatePayload {
        val response = channel.request(
            type = type,
            payload = JsonObject(emptyMap()),
            sessionToken = sessionToken,
            timeoutMs = config.requestTimeoutMs,
        )

        if (response.type != MessageType.QUEUE_UPDATE) {
            throw ClientException("Respuesta inesperada a $type: ${response.type}.")
        }

        return ProtocolCodec.decodePayload<QueueUpdatePayload>(response)
    }
}
