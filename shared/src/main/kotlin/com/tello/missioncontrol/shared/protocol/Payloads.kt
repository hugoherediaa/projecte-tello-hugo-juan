package com.tello.missioncontrol.shared.protocol

import com.tello.missioncontrol.shared.models.ServerError
import com.tello.missioncontrol.shared.models.SessionState
import com.tello.missioncontrol.shared.models.Telemetry
import com.tello.missioncontrol.shared.models.TurnToken
import kotlinx.serialization.Serializable

/**
 * Payloads que necesitan un contenedor propio.
 *
 * Otros mensajes usan directamente un modelo compartido como payload:
 * `AUTH_LOGIN` usa `Credentials`, `FLIGHT_ORDER` usa `FlightOrder` y
 * `FLIGHT_RESULT` usa `FlightResult`.
 */

@Serializable
data class QueueUpdatePayload(
    val session: SessionState,
)

@Serializable
data class TurnGrantedPayload(
    val turnToken: TurnToken,
)

@Serializable
data class TurnEndedPayload(
    val reason: TurnEndReason,
    val nextPilotUsername: String? = null,
)

@Serializable
data class TurnReleasePayload(
    val turnToken: String,
) {
    override fun toString(): String = "TurnReleasePayload(turnToken=***)"
}

@Serializable
data class TelemetryPayload(
    val telemetry: Telemetry,
)

@Serializable
data class ErrorPayload(
    val error: ServerError,
)
