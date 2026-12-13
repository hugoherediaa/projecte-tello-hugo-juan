package com.tello.missioncontrol.client.telemetry

import com.tello.missioncontrol.shared.models.Telemetry
import java.util.Locale

/**
 * Presentacion de la ultima telemetria recibida.
 *
 * [format] produce una linea estable con bateria, altura, temperatura y
 * velocidad. [ageMs] e [isStale] permiten avisar de muestras que ya no
 * representan el estado actual del dron: por defecto se consideran obsoletas
 * pasados [DEFAULT_MAX_AGE_MS].
 */
class TelemetryView(
    private val maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
) {

    init {
        require(maxAgeMs > 0) { "La antiguedad maxima debe ser positiva." }
    }

    /** Linea de telemetria; anade un aviso si la muestra esta obsoleta. */
    fun format(
        telemetry: Telemetry,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): String {
        val age = ageMs(telemetry, nowEpochMs)
        val suffix = if (age > maxAgeMs) {
            " (obsoleta, ${age / 1_000} s)"
        } else {
            ""
        }

        return "bat=${telemetry.batteryPercent}% " +
            "altura=${telemetry.heightCm}cm " +
            "temp=${oneDecimal(telemetry.temperatureC)}C " +
            "vel=${oneDecimal(telemetry.speedCmS)}cm/s" +
            suffix
    }

    /** Milisegundos transcurridos desde la captura; nunca es negativo. */
    fun ageMs(
        telemetry: Telemetry,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): Long = (nowEpochMs - telemetry.capturedAtEpochMs).coerceAtLeast(0L)

    /** True si la muestra supera [maxAgeMs]. */
    fun isStale(
        telemetry: Telemetry,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): Boolean = ageMs(telemetry, nowEpochMs) > maxAgeMs

    private fun oneDecimal(value: Double): String =
        String.format(Locale.ROOT, "%.1f", value)

    companion object {
        const val DEFAULT_MAX_AGE_MS = 3_000L
    }
}
