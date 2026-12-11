package com.tello.missioncontrol.server.api

import com.tello.missioncontrol.server.telemetry.TelemetryMode
import com.tello.missioncontrol.shared.models.Telemetry
import kotlinx.serialization.Serializable

/** Respuesta de `GET /api/v1/queue`. */
@Serializable
data class QueueResponse(
    val updatedAtEpochMs: Long,
    val activePilot: ActivePilot?,
    val waiting: List<WaitingEntry>,
)

/** Piloto que tiene el turno en el momento de la consulta. */
@Serializable
data class ActivePilot(
    val username: String,
    val turnEndsAtEpochMs: Long,
    val secondsRemaining: Int,
)

/**
 * Usuario en espera.
 *
 * [position] empieza en 1 y no cuenta al piloto activo.
 */
@Serializable
data class WaitingEntry(
    val position: Int,
    val username: String,
    val joinedAtEpochMs: Long,
)

/** Respuesta de `GET /api/v1/history`. */
@Serializable
data class HistoryResponse(
    val limit: Int,
    val total: Int,
    val entries: List<TurnHistoryEntry>,
)

/** Turno completado publicado en el historial. */
@Serializable
data class TurnHistoryEntry(
    val turnId: String,
    val username: String,
    val grantedAtEpochMs: Long,
    val endedAtEpochMs: Long,
    val durationSeconds: Int,
    val endReason: ApiTurnEndReason,
    val nextPilotUsername: String?,
)

/**
 * Motivo de fin de turno publicado por la API.
 *
 * `REPLACED` queda reservado y no forma parte del contrato de esta fase.
 */
@Serializable
enum class ApiTurnEndReason {
    RELEASED,
    EXPIRED,
    DISCONNECTED,
}

/** Respuesta de `GET /api/v1/telemetry`. */
@Serializable
data class TelemetryResponse(
    val available: Boolean,
    val droneMode: TelemetryMode,
    val telemetry: Telemetry?,
    val ageMs: Long?,
)

/** Envoltorio comun de los errores de la API. */
@Serializable
data class ApiErrorResponse(
    val error: ApiError,
)

/** Error estable de la API REST. */
@Serializable
data class ApiError(
    val code: String,
    val message: String,
)

/** Codigos estables de error documentados en el contrato OpenAPI. */
object ApiErrorCode {
    const val INVALID_QUERY = "INVALID_QUERY"
    const val NOT_FOUND = "NOT_FOUND"
    const val METHOD_NOT_ALLOWED = "METHOD_NOT_ALLOWED"
    const val INTERNAL_ERROR = "INTERNAL_ERROR"
    const val SERVICE_UNAVAILABLE = "SERVICE_UNAVAILABLE"
}
