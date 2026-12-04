package com.tello.missioncontrol.shared.models

import kotlinx.serialization.Serializable

/** Estado de un usuario respecto al control del dron. */
@Serializable
enum class ParticipantState {
    OBSERVING,
    WAITING,
    PILOTING,
    DISCONNECTED,
}

/** Entrada de la cola FIFO de pilotos. */
@Serializable
data class QueueEntry(
    val username: String,
    val position: Int,
    val joinedAtEpochMs: Long,
)

/** Fotografia completa de la cola en un instante. */
@Serializable
data class QueueSnapshot(
    val entries: List<QueueEntry>,
    val activePilotUsername: String? = null,
    val updatedAtEpochMs: Long,
)

/** Estado de sesion de un usuario conectado. */
@Serializable
data class SessionState(
    val username: String,
    val state: ParticipantState,
    val queuePosition: Int? = null,
    val estimatedWaitSeconds: Int? = null,
    val sessionSecondsRemaining: Int? = null,
)
