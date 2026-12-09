package com.tello.missioncontrol.client

import com.tello.missioncontrol.shared.models.ServerError
import com.tello.missioncontrol.shared.protocol.MessageType

/** Error controlado del cliente. */
open class ClientException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** La conexion se ha cerrado de forma local o remota. */
class ConnectionClosedException(
    message: String = "La conexion con el servidor se ha cerrado.",
    cause: Throwable? = null,
) : ClientException(message, cause)

/** El servidor no respondio dentro del plazo configurado. */
class RequestTimeoutException(
    val requestType: MessageType,
    timeoutMs: Long,
) : ClientException("La peticion $requestType no respondio en $timeoutMs ms.")

/** El servidor respondio con un mensaje ERROR. */
class ServerErrorException(
    val error: ServerError,
) : ClientException("${error.code}: ${error.message}")
