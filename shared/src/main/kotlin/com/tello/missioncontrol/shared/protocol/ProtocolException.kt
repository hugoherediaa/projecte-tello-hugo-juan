package com.tello.missioncontrol.shared.protocol

import com.tello.missioncontrol.shared.models.ErrorCode

/** Error controlado al interpretar un mensaje del protocolo. */
class ProtocolException(
    val code: ErrorCode,
    message: String,
    val requestId: String? = null,
) : Exception(message)
