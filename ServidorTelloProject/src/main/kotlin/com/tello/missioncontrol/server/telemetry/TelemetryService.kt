package com.tello.missioncontrol.server.telemetry

import com.tello.missioncontrol.shared.models.Telemetry
import kotlinx.coroutines.flow.StateFlow
import java.time.Clock

/**
 * Fuente de telemetria para la API.
 *
 * Solo lee valores publicados como [StateFlow], asi que [snapshot] no bloquea y
 * puede invocarse desde los hilos HTTP. No conoce el `DroneRuntime`: el modo
 * resuelto se recibe ya calculado desde el arranque del dron.
 *
 * [available] es verdadero solo si hay muestra y su antiguedad no supera
 * [maxAgeMs]. Una muestra caducada se conserva en el snapshot para que el
 * cliente pueda ver el ultimo dato conocido.
 */
class TelemetryService(
    private val telemetry: StateFlow<Telemetry?>,
    private val mode: StateFlow<TelemetryMode>,
    private val maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
    private val clock: Clock = Clock.systemUTC(),
) {

    init {
        require(maxAgeMs > 0) { "La antiguedad maxima debe ser positiva." }
    }

    /** Fotografia no bloqueante de la ultima telemetria conocida. */
    fun snapshot(): TelemetrySnapshot {
        val sample = telemetry.value
        val droneMode = mode.value

        if (sample == null) {
            return TelemetrySnapshot(
                available = false,
                droneMode = droneMode,
                telemetry = null,
                ageMs = null,
            )
        }

        // Un timestamp futuro se trata como muestra recien capturada.
        val ageMs = (clock.millis() - sample.capturedAtEpochMs).coerceAtLeast(0L)

        return TelemetrySnapshot(
            available = ageMs <= maxAgeMs,
            droneMode = droneMode,
            telemetry = sample,
            ageMs = ageMs,
        )
    }

    companion object {
        const val DEFAULT_MAX_AGE_MS = 5_000L
    }
}
