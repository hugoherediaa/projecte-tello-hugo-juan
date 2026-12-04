package com.tello.missioncontrol.shared.models

import kotlinx.serialization.Serializable

/** Token temporal que autoriza al piloto activo a enviar ordenes de vuelo. */
@Serializable
data class TurnToken(
    val value: String,
    val username: String,
    val issuedAtEpochMs: Long,
    val expiresAtEpochMs: Long,
    val sessionSeconds: Int = 60,
) {
    override fun toString(): String =
        "TurnToken(username=$username, issuedAtEpochMs=$issuedAtEpochMs, expiresAtEpochMs=$expiresAtEpochMs)"
}

/** Comandos de vuelo admitidos por el contrato. */
@Serializable
enum class FlightCommand {
    TAKEOFF,
    LAND,
    UP,
    DOWN,
    LEFT,
    RIGHT,
    FORWARD,
    BACK,
    CW,
    CCW,
    EMERGENCY,
}

/** Orden de vuelo enviada por el piloto activo. */
@Serializable
data class FlightOrder(
    val turnToken: String,
    val command: FlightCommand,
    val value: Int? = null,
) {
    override fun toString(): String = "FlightOrder(command=$command, value=$value)"
}

/** Resultado de ejecutar una orden de vuelo. */
@Serializable
data class FlightResult(
    val accepted: Boolean,
    val command: FlightCommand,
    val droneResponse: String? = null,
    val error: ServerError? = null,
    val executedAtEpochMs: Long,
)
