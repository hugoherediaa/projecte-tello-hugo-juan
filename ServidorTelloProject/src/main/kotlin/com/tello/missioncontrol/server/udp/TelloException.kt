package com.tello.missioncontrol.server.udp

import com.tello.missioncontrol.shared.models.ErrorCode

/**
 * Error controlado de comunicacion con el dron.
 *
 * [code] es el codigo del protocolo con el que se informara al cliente TCP.
 */
class TelloException(
    val code: ErrorCode,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)
