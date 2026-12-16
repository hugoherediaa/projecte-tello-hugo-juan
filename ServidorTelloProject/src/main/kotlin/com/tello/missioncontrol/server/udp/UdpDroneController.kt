package com.tello.missioncontrol.server.udp

import com.tello.missioncontrol.server.ServerConfig
import com.tello.missioncontrol.shared.models.ErrorCode
import com.tello.missioncontrol.shared.models.FlightCommand
import com.tello.missioncontrol.shared.models.FlightOrder
import com.tello.missioncontrol.shared.models.FlightResult
import com.tello.missioncontrol.shared.models.ServerError
import com.tello.missioncontrol.shared.models.Telemetry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import java.net.InetAddress

/**
 * Implementacion UDP de [DroneController].
 *
 * Compone dos sockets: comandos en 8889 y telemetria en 8890. El receptor se
 * arranca antes de enviar `command` para no perder los primeros paquetes de
 * estado.
 */
class UdpDroneController(
    private val host: String = TelloCommandClient.DEFAULT_HOST,
    private val commandPort: Int = TelloCommandClient.DEFAULT_PORT,
    telemetryPort: Int = TelloTelemetryReceiver.DEFAULT_PORT,
    private val commandTimeoutMs: Int = TelloCommandClient.DEFAULT_COMMAND_TIMEOUT_MS,
    private val takeoffLandTimeoutMs: Int = TelloCommandClient.DEFAULT_TAKEOFF_LAND_TIMEOUT_MS,
    commandDelayMs: Long = TelloCommandClient.DEFAULT_COMMAND_DELAY_MS,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : DroneController {

    constructor(
        config: ServerConfig,
        commandTimeoutMs: Int = TelloCommandClient.DEFAULT_COMMAND_TIMEOUT_MS,
        takeoffLandTimeoutMs: Int = TelloCommandClient.DEFAULT_TAKEOFF_LAND_TIMEOUT_MS,
        commandDelayMs: Long = TelloCommandClient.DEFAULT_COMMAND_DELAY_MS,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    ) : this(
        host = config.telloHost,
        commandPort = config.telloCommandPort,
        telemetryPort = config.telloTelemetryPort,
        commandTimeoutMs = commandTimeoutMs,
        takeoffLandTimeoutMs = takeoffLandTimeoutMs,
        commandDelayMs = commandDelayMs,
        scope = scope,
    )

    private val commandClient = TelloCommandClient(
        host = host,
        port = commandPort,
        commandTimeoutMs = commandTimeoutMs,
        takeoffLandTimeoutMs = takeoffLandTimeoutMs,
        commandDelayMs = commandDelayMs,
    )

    private val receiver = TelloTelemetryReceiver(
        bindPort = telemetryPort,
        scope = scope,
        acceptedAddress = InetAddress.getByName(host),
    )

    val target: String = "$host:$commandPort"

    override val telemetry: StateFlow<Telemetry?> = receiver.telemetry

    override suspend fun connect() {
        receiver.start()

        try {
            commandClient.connect()
        } catch (exception: Exception) {
            receiver.close()
            throw exception
        }
    }

    override suspend fun execute(order: FlightOrder): FlightResult {
        val command = try {
            toSdkCommand(order)
        } catch (exception: TelloException) {
            return failure(order, exception)
        }

        return try {
            val response = commandClient.send(command, timeoutFor(order.command))
            FlightResult(
                accepted = true,
                command = order.command,
                droneResponse = response,
                executedAtEpochMs = System.currentTimeMillis(),
            )
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: TelloException) {
            failure(order, exception)
        } catch (exception: Exception) {
            failure(
                order,
                TelloException(
                    code = ErrorCode.INTERNAL_ERROR,
                    message = "Error inesperado hablando con el dron: ${exception.message}",
                    cause = exception,
                ),
            )
        }
    }

    private fun failure(order: FlightOrder, exception: TelloException): FlightResult =
        FlightResult(
            accepted = false,
            command = order.command,
            droneResponse = null,
            error = ServerError(
                code = exception.code,
                message = exception.message ?: "Error de comunicacion con el dron",
            ),
            executedAtEpochMs = System.currentTimeMillis(),
        )

    private fun timeoutFor(command: FlightCommand): Int = when (command) {
        FlightCommand.TAKEOFF, FlightCommand.LAND -> takeoffLandTimeoutMs
        else -> commandTimeoutMs
    }

    private fun toSdkCommand(order: FlightOrder): String = when (order.command) {
        FlightCommand.TAKEOFF -> withoutValue(order, "takeoff")
        FlightCommand.LAND -> withoutValue(order, "land")
        FlightCommand.EMERGENCY -> withoutValue(order, "emergency")
        FlightCommand.UP -> "up ${distance(order)}"
        FlightCommand.DOWN -> "down ${distance(order)}"
        FlightCommand.LEFT -> "left ${distance(order)}"
        FlightCommand.RIGHT -> "right ${distance(order)}"
        FlightCommand.FORWARD -> "forward ${distance(order)}"
        FlightCommand.BACK -> "back ${distance(order)}"
        FlightCommand.CW -> "cw ${rotation(order)}"
        FlightCommand.CCW -> "ccw ${rotation(order)}"
    }

    private fun withoutValue(order: FlightOrder, command: String): String {
        if (order.value != null) {
            throw TelloException(
                code = ErrorCode.INVALID_COMMAND,
                message = "El comando ${order.command} no admite value",
            )
        }
        return command
    }

    private fun distance(order: FlightOrder): Int {
        val value = order.value ?: throw TelloException(
            code = ErrorCode.INVALID_COMMAND,
            message = "El comando ${order.command} requiere value en centimetros",
        )

        if (value !in MIN_DISTANCE_CM..MAX_DISTANCE_CM) {
            throw TelloException(
                code = ErrorCode.INVALID_COMMAND,
                message = "La distancia debe estar entre $MIN_DISTANCE_CM y $MAX_DISTANCE_CM cm",
            )
        }

        return value
    }

    private fun rotation(order: FlightOrder): Int {
        val value = order.value ?: throw TelloException(
            code = ErrorCode.INVALID_COMMAND,
            message = "El comando ${order.command} requiere value en grados",
        )

        if (value !in MIN_ROTATION_DEGREES..MAX_ROTATION_DEGREES) {
            throw TelloException(
                code = ErrorCode.INVALID_COMMAND,
                message = "El giro debe estar entre $MIN_ROTATION_DEGREES y $MAX_ROTATION_DEGREES grados",
            )
        }

        return value
    }

    override fun close() {
        receiver.close()
        commandClient.close()
    }

    companion object {
        private const val MIN_DISTANCE_CM = 20
        private const val MAX_DISTANCE_CM = 500
        private const val MIN_ROTATION_DEGREES = 1
        private const val MAX_ROTATION_DEGREES = 360
    }
}
