package com.tello.missioncontrol.server.history

import com.tello.missioncontrol.shared.protocol.TurnEndReason

/**
 * Registro del ciclo de vida de un turno para el historial.
 *
 * [start] se llama cuando el turno se concede de verdad. Devuelve un `turnId`
 * opaco que [end] usa para cerrar la entrada. [end] es tolerante a un `turnId`
 * nulo o desconocido: en ese caso no hace nada.
 */
interface TurnHistoryRecorder {

    /** Registra el inicio de un turno y devuelve su identificador opaco. */
    suspend fun start(
        username: String,
        grantedAtEpochMs: Long,
        expiresAtEpochMs: Long,
    ): String?

    /** Cierra el turno [turnId] con su motivo y el siguiente piloto, si se conoce. */
    suspend fun end(
        turnId: String?,
        endedAtEpochMs: Long,
        endReason: TurnEndReason,
        nextPilotUsername: String?,
    )
}

/** Implementacion que no registra nada, usada cuando el historial no esta activo. */
object NoOpTurnHistoryRecorder : TurnHistoryRecorder {

    override suspend fun start(
        username: String,
        grantedAtEpochMs: Long,
        expiresAtEpochMs: Long,
    ): String? = null

    override suspend fun end(
        turnId: String?,
        endedAtEpochMs: Long,
        endReason: TurnEndReason,
        nextPilotUsername: String?,
    ) = Unit
}
