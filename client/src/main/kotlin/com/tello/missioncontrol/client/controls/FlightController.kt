package com.tello.missioncontrol.client.controls

import com.tello.missioncontrol.client.ClientException
import com.tello.missioncontrol.shared.models.FlightCommand
import com.tello.missioncontrol.shared.models.FlightOrder

/**
 * Traduce la entrada de la CLI a [FlightOrder] y valida los parametros que
 * exige el contrato (`docs/protocol.md`, seccion 7).
 */
class FlightController {

    fun commandFor(text: String): FlightCommand? =
        FlightCommand.entries.firstOrNull { it.name.equals(text.trim(), ignoreCase = true) }

    fun requireValue(command: FlightCommand, rawValue: String?): Int? {
        if (command !in VALUE_COMMANDS) {
            if (rawValue != null) {
                throw ClientException("$command no admite valor.")
            }
            return null
        }

        val value = rawValue?.trim()?.toIntOrNull()
            ?: throw ClientException("$command requiere un valor numerico.")

        val range = if (command in DISTANCE_COMMANDS) {
            MIN_DISTANCE_CM..MAX_DISTANCE_CM
        } else {
            MIN_ROTATION_DEGREES..MAX_ROTATION_DEGREES
        }

        if (value !in range) {
            throw ClientException(
                "$command debe estar entre ${range.first} y ${range.last}.",
            )
        }
        return value
    }

    fun order(
        turnToken: String,
        commandText: String,
        rawValue: String? = null,
    ): FlightOrder {
        val command = commandFor(commandText)
            ?: throw ClientException("Comando de vuelo desconocido: $commandText.")

        return FlightOrder(
            turnToken = turnToken,
            command = command,
            value = requireValue(command, rawValue),
        )
    }

    companion object {
        private const val MIN_DISTANCE_CM = 20
        private const val MAX_DISTANCE_CM = 500
        private const val MIN_ROTATION_DEGREES = 1
        private const val MAX_ROTATION_DEGREES = 360

        private val VALUE_COMMANDS = setOf(
            FlightCommand.UP,
            FlightCommand.DOWN,
            FlightCommand.LEFT,
            FlightCommand.RIGHT,
            FlightCommand.FORWARD,
            FlightCommand.BACK,
            FlightCommand.CW,
            FlightCommand.CCW,
        )

        private val DISTANCE_COMMANDS = setOf(
            FlightCommand.UP,
            FlightCommand.DOWN,
            FlightCommand.LEFT,
            FlightCommand.RIGHT,
            FlightCommand.FORWARD,
            FlightCommand.BACK,
        )
    }
}
