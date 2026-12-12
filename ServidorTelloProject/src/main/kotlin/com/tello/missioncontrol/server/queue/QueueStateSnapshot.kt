package com.tello.missioncontrol.server.queue

import com.tello.missioncontrol.shared.models.QueueEntry

/**
 * Fotografia del estado de la cola para la API.
 *
 * [entries] conserva el orden FIFO y las posiciones 1-based que no cuentan al
 * piloto activo. No contiene conexiones ni tokens.
 */
data class QueueStateSnapshot(
    val entries: List<QueueEntry>,
    val activePilotUsername: String?,
    val activeTurnEndsAtEpochMs: Long?,
    val activeSecondsRemaining: Int?,
    val updatedAtEpochMs: Long,
)
