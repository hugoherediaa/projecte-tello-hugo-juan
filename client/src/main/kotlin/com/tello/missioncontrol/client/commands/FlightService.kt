package com.tello.missioncontrol.client.commands

import com.tello.missioncontrol.client.ClientConfig
import com.tello.missioncontrol.client.ClientException
import com.tello.missioncontrol.client.tcp.ControlChannel
import com.tello.missioncontrol.shared.models.FlightOrder
import com.tello.missioncontrol.shared.models.FlightResult
import com.tello.missioncontrol.shared.protocol.MessageType
import com.tello.missioncontrol.shared.protocol.ProtocolCodec
import com.tello.missioncontrol.shared.protocol.TurnEndedPayload
import com.tello.missioncontrol.shared.protocol.TurnReleasePayload

/** Envio de ordenes de vuelo y liberacion del turno. */
class FlightService(
    private val channel: ControlChannel,
    private val config: ClientConfig,
) {

    suspend fun sendOrder(
        sessionToken: String,
        order: FlightOrder,
    ): FlightResult {
        val response = channel.request(
            type = MessageType.FLIGHT_ORDER,
            payload = ProtocolCodec.encodePayload(order),
            sessionToken = sessionToken,
            timeoutMs = config.flightTimeoutMs,
        )

        if (response.type != MessageType.FLIGHT_RESULT) {
            throw ClientException("Respuesta inesperada a FLIGHT_ORDER: ${response.type}.")
        }

        return ProtocolCodec.decodePayload<FlightResult>(response)
    }

    suspend fun releaseTurn(
        sessionToken: String,
        turnToken: String,
    ): TurnEndedPayload? {
        val response = channel.request(
            type = MessageType.TURN_RELEASE,
            payload = ProtocolCodec.encodePayload(TurnReleasePayload(turnToken)),
            sessionToken = sessionToken,
            timeoutMs = config.requestTimeoutMs,
        )

        return if (response.type == MessageType.TURN_ENDED) {
            ProtocolCodec.decodePayload<TurnEndedPayload>(response)
        } else {
            null
        }
    }
}
