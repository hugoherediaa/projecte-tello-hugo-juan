package com.tello.missioncontrol.client.controls

import com.tello.missioncontrol.shared.models.TurnToken

/**
 * Cuenta atras del turno de vuelo.
 *
 * El servidor entrega en [TurnToken.expiresAtEpochMs] el instante exacto de
 * caducidad, asi que no hace falta ningun temporizador local: la cuenta atras
 * se calcula al consultarla con el reloj inyectado en [now].
 */
class TurnCountdown(
    private val now: () -> Long = System::currentTimeMillis,
) {

    /** Milisegundos que quedan de turno; nunca es negativo ni supera el turno. */
    fun remainingMillis(token: TurnToken?): Long {
        if (token == null) {
            return 0L
        }

        val remaining = token.expiresAtEpochMs - now()
        return remaining.coerceIn(0L, token.sessionSeconds.coerceAtLeast(0) * 1_000L)
    }

    /** Segundos que quedan, redondeando hacia arriba como hace el servidor. */
    fun remainingSeconds(token: TurnToken?): Int =
        ((remainingMillis(token) + 999L) / 1_000L).toInt()

    /** True si no hay turno o si ya ha caducado. */
    fun isExpired(token: TurnToken?): Boolean = remainingMillis(token) == 0L

    /** Texto corto para la CLI: `quedan 42 s`, `turno caducado` o `sin turno`. */
    fun format(token: TurnToken?): String {
        if (token == null) {
            return "sin turno"
        }

        val seconds = remainingSeconds(token)
        return if (seconds == 0) "turno caducado" else "quedan $seconds s"
    }
}
