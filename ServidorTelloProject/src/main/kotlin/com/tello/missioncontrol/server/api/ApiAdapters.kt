package com.tello.missioncontrol.server.api

import com.tello.missioncontrol.server.history.TurnHistoryEntry as DomainTurnHistoryEntry
import com.tello.missioncontrol.server.history.TurnHistoryPage
import com.tello.missioncontrol.server.history.TurnHistoryStore
import com.tello.missioncontrol.server.queue.QueueStateSnapshot
import com.tello.missioncontrol.server.queue.TurnManager
import com.tello.missioncontrol.server.telemetry.TelemetryService
import com.tello.missioncontrol.server.telemetry.TelemetrySnapshot
import com.tello.missioncontrol.shared.protocol.TurnEndReason

/**
 * Adaptadores entre los modelos de dominio y los modelos publicos de la API.
 *
 * Los paquetes `queue`, `history` y `telemetry` no dependen de `server/api`.
 */

/** Expone el snapshot del gestor de turnos como fuente de `/queue`. */
fun TurnManager.asQueueProvider(): QueueStateProvider = QueueStateProvider { snapshot() }

/** Expone los turnos completados del historial como fuente de `/history`. */
fun TurnHistoryStore.asHistoryProvider(): HistoryProvider =
    HistoryProvider { limit -> recent(limit) }

/** Expone la ultima telemetria como fuente de `/telemetry`. */
fun TelemetryService.asTelemetryProvider(): TelemetryProvider =
    TelemetryProvider { snapshot() }

fun QueueStateSnapshot.toResponse(): QueueResponse = QueueResponse(
    updatedAtEpochMs = updatedAtEpochMs,
    activePilot = activePilotUsername?.let { username ->
        ActivePilot(
            username = username,
            turnEndsAtEpochMs = requireNotNull(activeTurnEndsAtEpochMs) {
                "El piloto activo debe tener un instante de fin de turno."
            },
            secondsRemaining = activeSecondsRemaining ?: 0,
        )
    },
    waiting = entries.map { entry ->
        WaitingEntry(
            position = entry.position,
            username = entry.username,
            joinedAtEpochMs = entry.joinedAtEpochMs,
        )
    },
)

/** Convierte una pagina de historial aplicando el [limit] efectivo de la peticion. */
fun TurnHistoryPage.toResponse(limit: Int): HistoryResponse = HistoryResponse(
    limit = limit,
    total = total,
    entries = entries.map { entry -> entry.toResponse() },
)

/** Convierte el snapshot de telemetria en la respuesta publica. */
fun TelemetrySnapshot.toResponse(): TelemetryResponse = TelemetryResponse(
    available = available,
    droneMode = droneMode,
    telemetry = telemetry,
    ageMs = ageMs,
)

private fun DomainTurnHistoryEntry.toResponse(): TurnHistoryEntry = TurnHistoryEntry(
    turnId = turnId,
    username = username,
    grantedAtEpochMs = grantedAtEpochMs,
    endedAtEpochMs = endedAtEpochMs,
    durationSeconds = durationSeconds,
    endReason = endReason.toApiReason(),
    nextPilotUsername = nextPilotUsername,
)

private fun TurnEndReason.toApiReason(): ApiTurnEndReason = when (this) {
    TurnEndReason.RELEASED -> ApiTurnEndReason.RELEASED
    TurnEndReason.EXPIRED -> ApiTurnEndReason.EXPIRED
    TurnEndReason.DISCONNECTED -> ApiTurnEndReason.DISCONNECTED
    TurnEndReason.REPLACED -> throw IllegalArgumentException(
        "REPLACED queda reservado y no se publica en la API de la Fase 5.",
    )
}
