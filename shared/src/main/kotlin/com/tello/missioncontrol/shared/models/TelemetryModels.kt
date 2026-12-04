package com.tello.missioncontrol.shared.models

import kotlinx.serialization.Serializable

/** Telemetria normalizada recibida del dron. */
@Serializable
data class Telemetry(
    val batteryPercent: Int,
    val heightCm: Int,
    val temperatureC: Double,
    val speedCmS: Double,
    val capturedAtEpochMs: Long,
)
