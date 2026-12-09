package com.tello.missioncontrol.client.telemetry

import com.tello.missioncontrol.shared.models.Telemetry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Ultima telemetria recibida.
 *
 * En la Fase 4 solo se almacena; la presentacion detallada corresponde a la
 * Fase 5.
 */
class TelemetryStore {

    private val _telemetry = MutableStateFlow<Telemetry?>(null)
    val telemetry: StateFlow<Telemetry?> = _telemetry.asStateFlow()

    fun update(value: Telemetry) {
        _telemetry.value = value
    }

    fun clear() {
        _telemetry.value = null
    }
}
