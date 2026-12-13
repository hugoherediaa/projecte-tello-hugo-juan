package com.tello.missioncontrol.client.controls

import com.tello.missioncontrol.client.ClientSnapshot

/** Motivo por el que los controles de vuelo estan o no disponibles. */
enum class ControlState(val reason: String?) {
    ENABLED(null),
    DISCONNECTED("sin conexion con el servidor"),
    NOT_AUTHENTICATED("inicia sesion para volar"),
    NOT_PILOTING("solo el piloto activo puede volar"),
    TURN_EXPIRED("el turno ha caducado"),
    ;

    val isEnabled: Boolean
        get() = this == ENABLED
}

/**
 * Decide si el usuario puede enviar ordenes de vuelo.
 *
 * Solo se habilita cuando hay conexion, sesion iniciada, el usuario es el
 * piloto activo y su `TurnToken` sigue vigente. El resto de casos se explican
 * con un [ControlState] que la CLI puede mostrar al usuario.
 */
class ControlGate(
    private val countdown: TurnCountdown = TurnCountdown(),
) {

    fun state(snapshot: ClientSnapshot): ControlState = when {
        !snapshot.connected -> ControlState.DISCONNECTED
        snapshot.username.isNullOrBlank() -> ControlState.NOT_AUTHENTICATED
        !snapshot.isPiloting -> ControlState.NOT_PILOTING
        countdown.isExpired(snapshot.turnToken) -> ControlState.TURN_EXPIRED
        else -> ControlState.ENABLED
    }

    fun isEnabled(snapshot: ClientSnapshot): Boolean = state(snapshot).isEnabled
}
