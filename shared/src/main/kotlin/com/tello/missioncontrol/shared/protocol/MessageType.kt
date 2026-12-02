package com.tello.missioncontrol.shared.protocol

import kotlinx.serialization.Serializable

/** Tipos de mensaje del protocolo TCP. */
@Serializable
enum class MessageType {
    AUTH_LOGIN,
    AUTH_OK,
    QUEUE_JOIN,
    QUEUE_LEAVE,
    QUEUE_STATUS,
    QUEUE_UPDATE,
    TURN_GRANTED,
    TURN_ENDED,
    TURN_RELEASE,
    FLIGHT_ORDER,
    FLIGHT_RESULT,
    TELEMETRY,
    PING,
    PONG,
    ERROR,
}

/** Motivo por el que finaliza un turno de vuelo. */
@Serializable
enum class TurnEndReason {
    RELEASED,
    EXPIRED,
    DISCONNECTED,
    REPLACED,
}
