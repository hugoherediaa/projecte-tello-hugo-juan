package com.tello.missioncontrol.client

import com.tello.missioncontrol.shared.models.FlightResult
import com.tello.missioncontrol.shared.models.ParticipantState
import com.tello.missioncontrol.shared.models.ServerError
import com.tello.missioncontrol.shared.models.Telemetry
import com.tello.missioncontrol.shared.models.TurnToken

/**
 * Fotografia del estado del cliente.
 *
 * `TelloClient` la publica como `StateFlow` para que la CLI (y en la Fase 5 la
 * interfaz de control) reaccionen a los cambios sin consultar al servidor.
 */
data class ClientSnapshot(
    val connected: Boolean = false,
    val username: String? = null,
    val participantState: ParticipantState = ParticipantState.OBSERVING,
    val queuePosition: Int? = null,
    val estimatedWaitSeconds: Int? = null,
    val turnToken: TurnToken? = null,
    /** Segundos de turno restantes; se actualiza cada segundo mientras se pilota. */
    val turnSecondsRemaining: Int? = null,
    val telemetry: Telemetry? = null,
    val lastFlightResult: FlightResult? = null,
    val lastError: ServerError? = null,
) {
    val isPiloting: Boolean
        get() = participantState == ParticipantState.PILOTING && turnToken != null
}
