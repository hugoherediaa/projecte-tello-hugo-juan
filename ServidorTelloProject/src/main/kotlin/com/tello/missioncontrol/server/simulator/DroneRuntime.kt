package com.tello.missioncontrol.server.simulator

import com.tello.missioncontrol.server.ServerConfig
import com.tello.missioncontrol.server.udp.DroneController
import com.tello.missioncontrol.server.udp.UdpDroneController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.slf4j.LoggerFactory
import java.io.Closeable

/**
 * Decide entre dron real y simulado, arranca lo necesario y expone un
 * [DroneController] ya conectado.
 *
 * Con `tello.mode=auto` se prueba primero el dron real; si no responde, se
 * lanza el simulador y se conecta contra `127.0.0.1`.
 */
class DroneRuntime(
    private val config: ServerConfig,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : Closeable {

    private val logger = LoggerFactory.getLogger(DroneRuntime::class.java)

    var mode: DroneMode = DroneMode.AUTO
        private set

    private var controller: UdpDroneController? = null
    private var simulator: SimulatorProcess? = null

    val drone: DroneController
        get() = controller ?: throw IllegalStateException("DroneRuntime no se ha iniciado")

    suspend fun start() {
        val configured = try {
            DroneMode.parse(config.telloMode)
        } catch (exception: IllegalArgumentException) {
            throw SimulatorException(exception.message ?: "Modo de dron no valido", exception)
        }

        mode = when (configured) {
            DroneMode.REAL -> DroneMode.REAL
            DroneMode.SIMULATOR -> DroneMode.SIMULATOR
            DroneMode.AUTO -> if (detectRealDrone()) DroneMode.REAL else DroneMode.SIMULATOR
        }
        logger.info("Modo de dron: {}", mode)

        when (mode) {
            DroneMode.REAL -> startReal()
            DroneMode.SIMULATOR -> startSimulator()
            DroneMode.AUTO -> error("El modo AUTO deberia haberse resuelto antes de arrancar")
        }
    }

    private suspend fun detectRealDrone(): Boolean =
        DroneModeDetector(
            host = config.telloHost,
            port = config.telloCommandPort,
            timeoutMs = config.telloDetectionTimeoutMs,
        ).isDroneAvailable()

    private suspend fun startReal() {
        val udp = UdpDroneController(
            host = config.telloHost,
            commandPort = config.telloCommandPort,
            telemetryPort = config.telloTelemetryPort,
            scope = scope,
        )

        connect(udp)
        controller = udp
    }

    private suspend fun startSimulator() {
        val process = SimulatorProcess(
            host = config.simulatorHost,
            commandPort = config.telloCommandPort,
            telemetryPort = config.telloTelemetryPort,
            stateIntervalMs = config.simulatorStateIntervalMs.toLong(),
            initialBatteryPercent = config.simulatorInitialBattery,
            readyTimeoutMs = config.simulatorReadyTimeoutMs.toLong(),
        )
        simulator = process
        process.start()

        val udp = UdpDroneController(
            host = config.simulatorHost,
            commandPort = process.actualCommandPort,
            telemetryPort = process.actualTelemetryPort,
            scope = scope,
        )

        try {
            connect(udp)
        } catch (exception: Exception) {
            process.close()
            simulator = null
            throw exception
        }

        controller = udp
    }

    private suspend fun connect(udp: UdpDroneController) {
        try {
            udp.connect()
        } catch (exception: Exception) {
            udp.close()
            throw SimulatorException(
                "No se pudo conectar con el dron en ${udp.target}: ${exception.message}",
                exception,
            )
        }
    }

    override fun close() {
        runCatching { controller?.close() }
        controller = null

        runCatching { simulator?.close() }
        simulator = null

        // El scope se comparte con UdpDroneController; cerrarlo detiene
        // cualquier corrutina de telemetria que siguiera viva.
        scope.cancel()
    }
}
