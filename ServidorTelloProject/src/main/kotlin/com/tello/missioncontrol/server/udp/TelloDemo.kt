package com.tello.missioncontrol.server.udp

import com.tello.missioncontrol.server.ServerConfig
import com.tello.missioncontrol.shared.models.FlightCommand
import com.tello.missioncontrol.shared.models.FlightOrder
import com.tello.missioncontrol.shared.models.Telemetry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

private const val DEFAULT_OBSERVE_SECONDS = 15
private const val FIRST_TELEMETRY_TIMEOUT_MS = 5_000L
private const val TAKEOFF_STABILIZATION_MS = 5_000L
private const val LANDING_DELAY_MS = 5_000L
private const val EMERGENCY_LAND_TIMEOUT_MS = 15_000L
private const val MIN_BATTERY_PERCENT = 15

/**
 * Prueba manual del cliente UDP contra un Tello real.
 *
 * Por defecto solo conecta y muestra telemetria: no despega. Con `--fly`
 * ejecuta takeoff, espera, vuela y aterriza, con aterrizaje de emergencia al
 * cerrar el proceso.
 */
fun main(args: Array<String>) {
    val options = try {
        DemoOptions.parse(args)
    } catch (exception: IllegalArgumentException) {
        System.err.println(exception.message)
        printUsage()
        exitProcess(2)
    }

    if (options.help) {
        printUsage()
        return
    }

    val config = ServerConfig.load()
    val telemetryPort = options.telemetryPort ?: config.telloTelemetryPort
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val controller = UdpDroneController(
        host = options.host ?: config.telloHost,
        commandPort = options.commandPort ?: config.telloCommandPort,
        telemetryPort = telemetryPort,
        scope = scope,
    )

    val flying = AtomicBoolean(false)
    Runtime.getRuntime().addShutdownHook(
        Thread({
            if (flying.get()) {
                println("Cierre detectado: intentando aterrizar...")
                runBlocking {
                    withTimeoutOrNull(EMERGENCY_LAND_TIMEOUT_MS) {
                        runCatching {
                            controller.execute(
                                FlightOrder(
                                    turnToken = "demo-shutdown",
                                    command = FlightCommand.LAND,
                                ),
                            )
                        }.onFailure { println("No se pudo aterrizar al cerrar: ${it.message}") }
                    }
                }
            }
            controller.close()
            scope.cancel()
        }, "tello-demo-shutdown"),
    )

    var exitCode = 0

    try {
        runBlocking {
            println("Conectando con el Tello en ${controller.target} (telemetria UDP $telemetryPort)...")
            controller.connect()
            println("Conectado. Modo SDK activo.")

            val telemetry = awaitFirstTelemetry(controller)
            if (telemetry == null) {
                println("Aviso: no llega telemetria. Comprueba la Wi-Fi del Tello y que el dron este encendido.")
            } else {
                printTelemetry(telemetry)
            }

            if (!options.fly) {
                println("Modo solo lectura (${options.seconds} s). Usa --fly para despegar y aterrizar.")
                observe(controller, options.seconds)
            } else {
                val battery = telemetry?.batteryPercent ?: 0
                if (battery < MIN_BATTERY_PERCENT) {
                    println("Bateria insuficiente ($battery%). No se despega.")
                } else {
                    fly(controller, flying, options.seconds)
                }
            }
        }
    } catch (exception: Exception) {
        System.err.println("Error: ${exception.message}")
        exitCode = 1
    } finally {
        if (!flying.get()) {
            controller.close()
            scope.cancel()
        }
    }

    if (exitCode != 0) {
        exitProcess(exitCode)
    }
}

private suspend fun awaitFirstTelemetry(controller: DroneController): Telemetry? {
    val deadline = System.currentTimeMillis() + FIRST_TELEMETRY_TIMEOUT_MS

    while (System.currentTimeMillis() < deadline) {
        controller.telemetry.value?.let { return it }
        delay(100)
    }

    return controller.telemetry.value
}

private suspend fun observe(controller: DroneController, seconds: Int) {
    val end = System.currentTimeMillis() + seconds * 1_000L
    var lastPrintedAt = 0L

    while (System.currentTimeMillis() < end) {
        val now = System.currentTimeMillis()
        if (now - lastPrintedAt >= 1_000) {
            controller.telemetry.value?.let(::printTelemetry)
            lastPrintedAt = now
        }
        delay(100)
    }
}

private suspend fun fly(controller: DroneController, flying: AtomicBoolean, seconds: Int) {
    println("Despegando...")
    flying.set(true)

    val takeoff = controller.execute(
        FlightOrder(turnToken = "demo-takeoff", command = FlightCommand.TAKEOFF),
    )
    if (!takeoff.accepted) {
        flying.set(false)
        println("No se pudo despegar: ${takeoff.error?.message ?: takeoff.droneResponse}")
        return
    }

    println("En el aire. Estabilizando...")
    delay(TAKEOFF_STABILIZATION_MS)

    println("Volando $seconds s...")
    observe(controller, seconds)

    println("Aterrizando...")
    val land = controller.execute(
        FlightOrder(turnToken = "demo-land", command = FlightCommand.LAND),
    )
    if (!land.accepted) {
        println("No se pudo aterrizar: ${land.error?.message ?: land.droneResponse}")
        return
    }

    delay(LANDING_DELAY_MS)
    flying.set(false)
    println("Aterrizado.")
}

private fun printTelemetry(telemetry: Telemetry) {
    println(
        "Bateria: ${telemetry.batteryPercent}% | altura: ${telemetry.heightCm} cm | " +
            "temperatura: ${telemetry.temperatureC} C | velocidad: ${telemetry.speedCmS} cm/s",
    )
}

private data class DemoOptions(
    val fly: Boolean,
    val seconds: Int,
    val host: String?,
    val commandPort: Int?,
    val telemetryPort: Int?,
    val help: Boolean,
) {
    companion object {
        fun parse(args: Array<String>): DemoOptions {
            var fly = false
            var seconds = DEFAULT_OBSERVE_SECONDS
            var host: String? = null
            var commandPort: Int? = null
            var telemetryPort: Int? = null
            var help = false

            for (argument in args) {
                when {
                    argument == "--fly" -> fly = true
                    argument == "--help" || argument == "-h" -> help = true
                    argument.startsWith("--seconds=") ->
                        seconds = positiveInt(argument, "--seconds")
                    argument.startsWith("--host=") ->
                        host = argument.substringAfter('=').takeIf { it.isNotBlank() }
                            ?: throw IllegalArgumentException("--host no puede estar vacio")
                    argument.startsWith("--command-port=") ->
                        commandPort = port(argument, "--command-port")
                    argument.startsWith("--telemetry-port=") ->
                        telemetryPort = port(argument, "--telemetry-port")
                    else -> throw IllegalArgumentException("Argumento desconocido: $argument")
                }
            }

            return DemoOptions(fly, seconds, host, commandPort, telemetryPort, help)
        }

        private fun positiveInt(argument: String, name: String): Int =
            argument.substringAfter('=').toIntOrNull()?.takeIf { it > 0 }
                ?: throw IllegalArgumentException("$name debe ser un entero positivo")

        private fun port(argument: String, name: String): Int =
            argument.substringAfter('=').toIntOrNull()?.takeIf { it in 1..65535 }
                ?: throw IllegalArgumentException("$name debe estar entre 1 y 65535")
    }
}

private fun printUsage() {
    println(
        """
        Uso: :server:telloDemo [opciones]

          --fly                     Despega, vuela y aterriza (por defecto solo lee telemetria).
          --seconds=N               Segundos de vuelo u observacion (defecto $DEFAULT_OBSERVE_SECONDS).
          --host=IP                 IP del Tello (defecto: tello.host de server.properties).
          --command-port=PUERTO     Puerto UDP de comandos (defecto 8889).
          --telemetry-port=PUERTO   Puerto UDP de telemetria (defecto 8890).
          -h, --help                Muestra esta ayuda.
        """.trimIndent(),
    )
}
