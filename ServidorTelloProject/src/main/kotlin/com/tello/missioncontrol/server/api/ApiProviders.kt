package com.tello.missioncontrol.server.api

import com.tello.missioncontrol.server.history.TurnHistoryPage
import com.tello.missioncontrol.server.queue.QueueStateSnapshot
import com.tello.missioncontrol.server.telemetry.TelemetrySnapshot

/** Fuente del estado de la cola para la API. */
fun interface QueueStateProvider {
    suspend fun snapshot(): QueueStateSnapshot
}

/** Fuente del historial de turnos completados para la API. */
fun interface HistoryProvider {
    suspend fun recent(limit: Int): TurnHistoryPage
}

/** Fuente de la ultima telemetria para la API. */
fun interface TelemetryProvider {
    fun snapshot(): TelemetrySnapshot
}
