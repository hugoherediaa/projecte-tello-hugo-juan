package com.tello.missioncontrol.server.telemetry

import com.tello.missioncontrol.shared.models.Telemetry

/** Estado de telemetria preparado para la API. */
data class TelemetrySnapshot(
    val available: Boolean,
    val droneMode: TelemetryMode,
    val telemetry: Telemetry?,
    val ageMs: Long?,
)
