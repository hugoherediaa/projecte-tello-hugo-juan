package com.tello.missioncontrol.server.authentication

import com.tello.missioncontrol.server.security.PasswordHash
import com.tello.missioncontrol.server.security.PasswordHasher
import com.tello.missioncontrol.server.security.TokenService
import com.tello.missioncontrol.shared.models.AuthResult

/** Resultado de un intento de login. */
sealed interface AuthOutcome {

    data class Success(
        val result: AuthResult,
        /** Conexion anterior del mismo usuario, si habia una y es distinta. */
        val replacedConnectionId: String? = null,
    ) : AuthOutcome

    data object InvalidCredentials : AuthOutcome
}

/**
 * Validacion de credenciales y emision del token de sesion.
 *
 * El bloqueo por intentos fallidos no vive aqui: cada conexion lleva su propio
 * [LoginAttemptTracker] y decide cuando cerrar. Asi el servicio queda sin
 * estado de conexion y es facil de probar.
 */
class AuthService(
    private val userRepository: UserRepository,
    private val passwordHasher: PasswordHasher = PasswordHasher(),
    private val tokenService: TokenService = TokenService(),
) {

    /**
     * Hash de relleno para verificar tambien cuando el usuario no existe.
     * Evita que el tiempo de respuesta delate si un nombre esta registrado.
     */
    private val dummyHash: PasswordHash = passwordHasher.hash("dummy-password")

    fun authenticate(
        username: String,
        password: String,
        connectionId: String,
    ): AuthOutcome {
        require(connectionId.isNotBlank()) { "El connectionId no puede estar vacio." }

        val trimmedUsername = username.trim()
        if (trimmedUsername.isEmpty() || password.isEmpty()) {
            return AuthOutcome.InvalidCredentials
        }

        val user = userRepository.findByUsername(trimmedUsername)
        if (user == null) {
            passwordHasher.verify(password, dummyHash)
            return AuthOutcome.InvalidCredentials
        }

        if (!passwordHasher.verify(password, user.salt, user.passwordHash)) {
            return AuthOutcome.InvalidCredentials
        }

        val issued = tokenService.issueSessionToken(trimmedUsername, connectionId)

        return AuthOutcome.Success(
            result = AuthResult(
                username = trimmedUsername,
                sessionToken = issued.token,
            ),
            replacedConnectionId = issued.replacedConnectionId,
        )
    }
}
