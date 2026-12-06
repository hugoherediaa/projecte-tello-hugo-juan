package com.tello.missioncontrol.server.authentication

/**
 * Contador de intentos de login fallidos de una conexion.
 *
 * Es intencionadamente pequeno y sin sincronizacion: cada [ClientSession] tiene
 * el suyo y solo lo usa su propia corrutina.
 */
class LoginAttemptTracker(
    private val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
) {

    init {
        require(maxAttempts > 0) { "El maximo de intentos debe ser positivo." }
    }

    var failedAttempts: Int = 0
        private set

    val isBlocked: Boolean
        get() = failedAttempts >= maxAttempts

    /** Suma un fallo y devuelve el total acumulado. */
    fun recordFailure(): Int {
        failedAttempts++
        return failedAttempts
    }

    /** Reinicia el contador tras un login correcto. */
    fun reset() {
        failedAttempts = 0
    }

    companion object {
        const val DEFAULT_MAX_ATTEMPTS = 3
    }
}
