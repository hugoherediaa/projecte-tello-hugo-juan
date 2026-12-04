package com.tello.missioncontrol.server.simulator

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlin.system.exitProcess

/**
 * Entry point del simulador cuando se lanza como proceso hijo.
 *
 * Imprime una linea `SIMULATOR_READY command=<puerto> telemetry=<puerto>` para
 * que [SimulatorProcess] sepa cuando esta listo.
 */
fun main(args: Array<String>) {
    val options = try {
        SimulatorOptions.parse(args)
    } catch (exception: IllegalArgumentException) {
        System.err.println("SIMULATOR_ERROR ${exception.message}")
        exitProcess(2)
    }

    val simulator = TelloSimulator(
        bindHost = options.host,
        commandPort = options.commandPort,
        telemetryPort = options.telemetryPort,
        stateIntervalMs = options.stateIntervalMs,
        initialBatteryPercent = options.battery,
    )

    try {
        simulator.start()
    } catch (exception: SimulatorException) {
        System.err.println("SIMULATOR_ERROR ${exception.message}")
        exitProcess(1)
    }

    Runtime.getRuntime().addShutdownHook(
        Thread({ simulator.close() }, "tello-simulator-shutdown"),
    )

    println(
        "SIMULATOR_READY command=${simulator.localCommandPort} telemetry=${options.telemetryPort}",
    )
    System.out.flush()

    // El proceso vive hasta que el servidor lo destruya.
    runBlocking { awaitCancellation() }
}

private data class SimulatorOptions(
    val host: String,
    val commandPort: Int,
    val telemetryPort: Int,
    val stateIntervalMs: Long,
    val battery: Int,
) {
    companion object {
        fun parse(args: Array<String>): SimulatorOptions {
            var host = TelloSimulator.DEFAULT_HOST
            var commandPort = TelloSimulator.DEFAULT_COMMAND_PORT
            var telemetryPort = TelloSimulator.DEFAULT_TELEMETRY_PORT
            var stateIntervalMs = TelloSimulator.DEFAULT_STATE_INTERVAL_MS
            var battery = TelloSimulator.DEFAULT_INITIAL_BATTERY

            for (argument in args) {
                when {
                    argument.startsWith("--host=") ->
                        host = argument.substringAfter('=').takeIf { it.isNotBlank() }
                            ?: throw IllegalArgumentException("--host no puede estar vacio")
                    argument.startsWith("--command-port=") ->
                        commandPort = port(argument, "--command-port", allowZero = true)
                    argument.startsWith("--telemetry-port=") ->
                        telemetryPort = port(argument, "--telemetry-port", allowZero = true)
                    argument.startsWith("--state-interval-ms=") ->
                        stateIntervalMs = positiveLong(argument, "--state-interval-ms")
                    argument.startsWith("--battery=") ->
                        battery = battery(argument)
                    else -> throw IllegalArgumentException("Argumento desconocido: $argument")
                }
            }

            return SimulatorOptions(host, commandPort, telemetryPort, stateIntervalMs, battery)
        }

        private fun port(argument: String, name: String, allowZero: Boolean): Int {
            val minimum = if (allowZero) 0 else 1
            return argument.substringAfter('=').toIntOrNull()?.takeIf { it in minimum..65535 }
                ?: throw IllegalArgumentException("$name debe estar entre $minimum y 65535")
        }

        private fun positiveLong(argument: String, name: String): Long =
            argument.substringAfter('=').toLongOrNull()?.takeIf { it > 0 }
                ?: throw IllegalArgumentException("$name debe ser un entero positivo")

        private fun battery(argument: String): Int =
            argument.substringAfter('=').toIntOrNull()?.takeIf { it in 0..100 }
                ?: throw IllegalArgumentException("--battery debe estar entre 0 y 100")
    }
}
