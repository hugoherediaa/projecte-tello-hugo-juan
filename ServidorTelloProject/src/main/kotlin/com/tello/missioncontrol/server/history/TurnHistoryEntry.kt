package com.tello.missioncontrol.server.history

import com.tello.missioncontrol.shared.protocol.TurnEndReason

/** Turno completado que se conserva en el historial en memoria. */
data class TurnHistoryEntry(
    val turnId: String,
    val username: String,
    val grantedAtEpochMs: Long,
    val endedAtEpochMs: Long,
    val durationSeconds: Int,
    val endReason: TurnEndReason,
    val nextPilotUsername: String?,
)

/** Pagina de historial completado devuelta por el store. */
data class TurnHistoryPage(
    val total: Int,
    val entries: List<TurnHistoryEntry>,
)
