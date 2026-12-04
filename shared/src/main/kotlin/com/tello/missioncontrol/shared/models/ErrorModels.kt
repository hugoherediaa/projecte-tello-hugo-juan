package com.tello.missioncontrol.shared.models

import kotlinx.serialization.Serializable

/** Codigos de error estables del protocolo. */
@Serializable
enum class ErrorCode {
    INVALID_CREDENTIALS,
    UNAUTHENTICATED,
    INVALID_TOKEN,
    TOKEN_EXPIRED,
    NOT_YOUR_TURN,
    QUEUE_ALREADY_JOINED,
    QUEUE_EMPTY,
    INVALID_COMMAND,
    MALFORMED_MESSAGE,
    UNSUPPORTED_TYPE,
    NOT_IMPLEMENTED,
    MESSAGE_TOO_LARGE,
    DRONE_UNAVAILABLE,
    COMMAND_TIMEOUT,
    INTERNAL_ERROR,
}

/** Contenido de un mensaje de error del servidor. */
@Serializable
data class ServerError(
    val code: ErrorCode,
    val message: String,
    val details: String? = null,
)
