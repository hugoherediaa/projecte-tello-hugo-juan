package com.tello.missioncontrol.shared.models

import kotlinx.serialization.Serializable

/** Credenciales enviadas por el cliente durante el login. */
@Serializable
data class Credentials(
    val username: String,
    val password: String,
) {
    override fun toString(): String = "Credentials(username=$username, password=***)"
}

/** Token de sesion emitido tras un login correcto. */
@Serializable
data class SessionToken(
    val value: String,
    val username: String,
    val issuedAtEpochMs: Long,
    val expiresAtEpochMs: Long,
) {
    override fun toString(): String =
        "SessionToken(username=$username, issuedAtEpochMs=$issuedAtEpochMs, expiresAtEpochMs=$expiresAtEpochMs)"
}

/** Respuesta de un login correcto. */
@Serializable
data class AuthResult(
    val username: String,
    val sessionToken: SessionToken,
)
