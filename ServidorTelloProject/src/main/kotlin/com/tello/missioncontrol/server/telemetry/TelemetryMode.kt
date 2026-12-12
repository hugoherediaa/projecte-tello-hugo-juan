package com.tello.missioncontrol.server.telemetry

import kotlinx.serialization.Serializable

/** Modo del runtime del dron expuesto por la API. */
@Serializable
enum class TelemetryMode {
    REAL,
    SIMULATOR,
    DISABLED,
    UNKNOWN,
}
