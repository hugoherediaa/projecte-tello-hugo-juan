package com.tello.missioncontrol.server.udp

import com.tello.missioncontrol.shared.models.Telemetry
import kotlin.math.sqrt

/**
 * Estado del Tello tal y como llega por el puerto UDP 8890.
 *
 * El dron envia cadenas como `pitch:0;roll:0;...;bat:87;...`. Se ignoran los
 * campos desconocidos para tolerar cambios de firmware.
 */
data class TelloState(
    val batteryPercent: Int?,
    val heightCm: Int?,
    val temperatureLowC: Int?,
    val temperatureHighC: Int?,
    val speedCmS: Double?,
    val flightTimeSeconds: Int?,
    val raw: Map<String, String>,
) {
    /** Temperatura media del dron, o la unica que haya llegado. */
    val temperatureC: Double?
        get() = when {
            temperatureLowC != null && temperatureHighC != null ->
                (temperatureLowC + temperatureHighC) / 2.0
            else -> (temperatureLowC ?: temperatureHighC)?.toDouble()
        }

    /** Convierte el estado al modelo compartido, o null si falta la bateria. */
    fun toTelemetry(capturedAtEpochMs: Long = System.currentTimeMillis()): Telemetry? {
        val battery = batteryPercent ?: return null

        return Telemetry(
            batteryPercent = battery,
            heightCm = heightCm ?: 0,
            temperatureC = temperatureC ?: 0.0,
            speedCmS = speedCmS ?: 0.0,
            capturedAtEpochMs = capturedAtEpochMs,
        )
    }

    companion object {
        /** Devuelve null si el paquete no contiene al menos el campo `bat`. */
        fun parse(packet: String): TelloState? {
            val fields = mutableMapOf<String, String>()

            packet.split(';').forEach { token ->
                val separator = token.indexOf(':')
                if (separator <= 0) return@forEach

                val key = token.substring(0, separator).trim().lowercase()
                val value = token.substring(separator + 1).trim()
                if (key.isNotEmpty() && value.isNotEmpty()) {
                    fields[key] = value
                }
            }

            if (!fields.containsKey("bat")) return null

            val vgx = fields["vgx"]?.toIntOrNull()
            val vgy = fields["vgy"]?.toIntOrNull()
            val vgz = fields["vgz"]?.toIntOrNull()
            val speed = if (vgx != null && vgy != null && vgz != null) {
                sqrt(vgx.toDouble() * vgx + vgy.toDouble() * vgy + vgz.toDouble() * vgz)
            } else {
                null
            }

            return TelloState(
                batteryPercent = fields["bat"]?.toIntOrNull(),
                heightCm = fields["h"]?.toIntOrNull(),
                temperatureLowC = fields["templ"]?.toIntOrNull(),
                temperatureHighC = fields["temph"]?.toIntOrNull(),
                speedCmS = speed,
                flightTimeSeconds = fields["time"]?.toIntOrNull(),
                raw = fields.toMap(),
            )
        }
    }
}
