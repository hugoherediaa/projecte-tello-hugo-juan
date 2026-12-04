package com.tello.missioncontrol.server.tcp

import com.tello.missioncontrol.shared.models.ErrorCode
import com.tello.missioncontrol.shared.protocol.MessageType
import com.tello.missioncontrol.shared.protocol.ProtocolMessage

/**
 * Respuestas de la Fase 2.
 *
 * La autenticacion, la cola y las ordenes de vuelo llegan en fases posteriores.
 * Hasta entonces esos mensajes responden NOT_IMPLEMENTED.
 */
class MessageDispatcher {

    suspend fun dispatch(session: ClientSession, message: ProtocolMessage) {
        when (message.type) {
            MessageType.PING -> session.send(
                ProtocolMessage(
                    type = MessageType.PONG,
                    requestId = message.requestId,
                ),
            )

            MessageType.AUTH_LOGIN,
            MessageType.QUEUE_JOIN,
            MessageType.QUEUE_LEAVE,
            MessageType.QUEUE_STATUS,
            MessageType.TURN_RELEASE,
            MessageType.FLIGHT_ORDER,
            -> session.sendError(
                code = ErrorCode.NOT_IMPLEMENTED,
                message = "El mensaje ${message.type} todavia no esta implementado.",
                requestId = message.requestId,
            )

            else -> session.sendError(
                code = ErrorCode.UNSUPPORTED_TYPE,
                message = "El tipo ${message.type} no es valido en esta direccion.",
                requestId = message.requestId,
            )
        }
    }
}
