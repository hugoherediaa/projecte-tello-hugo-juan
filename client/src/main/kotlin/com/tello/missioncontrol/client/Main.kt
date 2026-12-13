package com.tello.missioncontrol.client

import com.tello.missioncontrol.client.controls.ControlGate
import com.tello.missioncontrol.client.telemetry.TelemetryView
import com.tello.missioncontrol.client.ui.FlightControlPanel
import com.tello.missioncontrol.shared.models.SessionState
import com.tello.missioncontrol.shared.models.Telemetry
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

private val FLIGHT_COMMANDS = setOf(
    "takeoff",
    "land",
    "up",
    "down",
    "left",
    "right",
    "forward",
    "back",
    "cw",
    "ccw",
    "emergency",
)

fun main(args: Array<String>) {
    val options = try {
        CliOptions.parse(args)
    } catch (exception: IllegalArgumentException) {
        System.err.println(exception.message)
        return
    }

    if (options.help) {
        printHelp()
        return
    }

    val config = ClientConfig.load()

    runBlocking {
        val client = TelloClient(config)
        var lastPrinted: ClientSnapshot? = null

        val statePrinter = launch {
            client.state.collect { snapshot ->
                // La telemetria tiene su propio canal de impresion. El estado
                // cambia con la conexion, la cola, el turno y su cuenta atras.
                val comparable = snapshot.copy(telemetry = null)
                if (lastPrinted?.copy(telemetry = null) != comparable) {
                    lastPrinted = snapshot
                    println("\n[estado] ${describe(snapshot)}")
                }
            }
        }

        // La telemetria cambia mucho mas a menudo que el estado. Se imprime solo
        // cuando cambia algun dato util, ignorando la marca de captura.
        var lastTelemetry: Telemetry? = null
        val telemetryPrinter = launch {
            client.telemetry.collect { telemetry ->
                if (telemetry == null) {
                    return@collect
                }

                val comparable = telemetry.copy(capturedAtEpochMs = 0L)
                if (comparable == lastTelemetry?.copy(capturedAtEpochMs = 0L)) {
                    return@collect
                }

                lastTelemetry = telemetry
                println("\n[telemetria] ${telemetryView.format(telemetry)}")
            }
        }

        try {
            client.connect()
            println(
                "Conectado a ${config.serverHost}:${config.effectivePort}" +
                    " (TLS=${config.tlsEnabled})",
            )

            if (options.username != null) {
                val password = options.password
                    ?: System.getenv("TELLO_PASSWORD")
                    ?: readPassword()
                val result = client.login(options.username, password)
                println("Sesion iniciada como ${result.username}.")
            }

            commandLoop(client)
        } catch (exception: ServerErrorException) {
            System.err.println("[error] ${exception.error.code}: ${exception.error.message}")
        } catch (exception: ClientException) {
            System.err.println("[error] ${exception.message}")
        } catch (exception: Exception) {
            System.err.println("[error] ${exception.message ?: exception::class.simpleName}")
        } finally {
            telemetryPrinter.cancel()
            statePrinter.cancel()
            client.disconnect()
        }
    }
}

private suspend fun commandLoop(client: TelloClient) {
    while (true) {
        print("> ")
        System.out.flush()

        val line = readlnOrNull() ?: break
        val parts = line.trim().split(WHITESPACE).filter { it.isNotEmpty() }
        if (parts.isEmpty()) {
            continue
        }

        val command = parts[0].lowercase()

        try {
            when {
                command == "help" -> printHelp()

                command == "connect" -> println(
                    if (client.state.value.connected) {
                        "Ya estas conectado."
                    } else {
                        "La conexion esta cerrada; reinicia el cliente."
                    },
                )

                command == "login" -> {
                    val username = parts.getOrNull(1)
                        ?: throw ClientException("Uso: login <usuario>")
                    val password = System.getenv("TELLO_PASSWORD") ?: readPassword()
                    val result = client.login(username, password)
                    println("Sesion iniciada como ${result.username}.")
                }

                command == "join" -> {
                    val update = client.joinQueue()
                    println(
                        "[cola] ${update.session.state}" +
                            " posicion=${update.session.queuePosition ?: "-"}",
                    )
                }

                command == "leave" -> {
                    val update = client.leaveQueue()
                    println("[cola] ${update.session.state}")
                }

                command == "status" -> {
                    val update = client.queueStatus()
                    println("[estado] ${describeSession(update.session)}")
                }

                command == "release" -> {
                    val ended = client.releaseTurn()
                    println("[turno] ${ended?.reason ?: "liberado"}")
                }

                command == "telemetry" -> println(
                    client.telemetry.value?.let { telemetry ->
                        telemetryView.format(telemetry)
                    } ?: "Sin telemetria.",
                )

                command == "panel" -> println(controlPanel.render(client.state.value))

                command == "quit" || command == "exit" -> {
                    println("Cerrando cliente...")
                    break
                }

                command in FLIGHT_COMMANDS -> {
                    val value = parts.getOrNull(1)
                    if (parts.size > 2) {
                        throw ClientException("Uso: $command${if (value == null) "" else " <valor>"}")
                    }

                    val control = controlGate.state(client.state.value)
                    if (!control.isEnabled) {
                        println("[bloqueado] ${control.reason}")
                    } else {
                        val result = client.sendOrder(command, value)
                        if (result.accepted) {
                            val response = result.droneResponse?.let { " ($it)" } ?: ""
                            println("[ok] ${result.command}$response")
                        } else {
                            val error = result.error
                            println(
                                "[rechazado] ${result.command}" +
                                    if (error == null) "" else ": ${error.code} - ${error.message}",
                            )
                        }
                    }
                }

                else -> println("Comando desconocido. Escribe 'help'.")
            }
        } catch (exception: ServerErrorException) {
            println("[error] ${exception.error.code}: ${exception.error.message}")
        } catch (exception: ClientException) {
            println("[error] ${exception.message}")
        }
    }
}

private fun printHelp() {
    println(
        """
        Tello Mission Control - cliente TCP/TLS 

        Uso: :client:run [--user <usuario>] [--password <contrasena>]

        Conexion y sesion:
          connect              Comprueba el estado de la conexion.
          login <usuario>      Inicia sesion (pide la contrasena).
          status               Consulta el estado propio en la cola.
          join                 Solicita entrar en la cola FIFO.
          leave                Abandona la cola sin tener turno.
          release              Libera voluntariamente el turno.

        Vuelo (solo si eres el piloto activo):
          takeoff | land | emergency
          up|down|left|right|forward|back <cm>    (20-500 cm)
          cw|ccw <grados>                          (1-360)

        Otros:
          panel                Muestra el panel de control completo.
          telemetry            Muestra la ultima telemetria recibida.
          help                 Muestra esta ayuda.
          quit | exit          Cierra la conexion y sale.

        Las ordenes de vuelo solo se envian con el turno activo; si no lo
        tienes, la CLI explica el motivo y no envia nada.
        La contrasena tambien se puede pasar con la variable TELLO_PASSWORD.
        """.trimIndent(),
    )
}

private fun describe(snapshot: ClientSnapshot): String = buildString {
    append(if (snapshot.connected) "conectado" else "desconectado")
    snapshot.username?.let { append(" usuario=").append(it) }
    append(" estado=").append(snapshot.participantState)
    snapshot.queuePosition?.let { append(" cola=").append(it) }
    snapshot.estimatedWaitSeconds?.let { append(" espera~").append(it).append("s") }
    snapshot.turnToken?.let { token ->
        append(" turno=").append(token.username)
        snapshot.turnSecondsRemaining?.let { append(" quedan=").append(it).append("s") }
    }
    snapshot.lastError?.let { append(" error=").append(it.code) }
}

private fun describeSession(session: SessionState): String =
    buildString {
        append(session.state)
        session.queuePosition?.let { append(" posicion=").append(it) }
        session.estimatedWaitSeconds?.let { append(" espera~").append(it).append("s") }
        session.sessionSecondsRemaining?.let { append(" restante=").append(it).append("s") }
    }

private fun readPassword(prompt: String = "Contrasena: "): String {
    val console = System.console()
    if (console != null) {
        val characters = console.readPassword(prompt) ?: CharArray(0)
        return try {
            String(characters)
        } finally {
            characters.fill('\u0000')
        }
    }

    print(prompt)
    System.out.flush()
    return readlnOrNull() ?: ""
}

private data class CliOptions(
    val username: String?,
    val password: String?,
    val help: Boolean,
) {
    companion object {
        fun parse(args: Array<String>): CliOptions {
            var username: String? = null
            var password: String? = null
            var help = false
            var index = 0

            while (index < args.size) {
                when (val argument = args[index]) {
                    "-h", "--help" -> help = true
                    "--user" -> {
                        username = args.getOrNull(++index)
                            ?: throw IllegalArgumentException("Falta el valor de --user.")
                    }
                    "--password" -> {
                        password = args.getOrNull(++index)
                            ?: throw IllegalArgumentException("Falta el valor de --password.")
                    }
                    else -> throw IllegalArgumentException("Argumento desconocido: $argument")
                }
                index++
            }

            return CliOptions(username, password, help)
        }
    }
}

private val WHITESPACE = Regex("\\s+")
private val telemetryView = TelemetryView()
private val controlGate = ControlGate()
private val controlPanel = FlightControlPanel()
