package com.tello.missioncontrol.server.simulator

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.io.Closeable
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketAddress
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dron Tello simulado por UDP.
 *
 * Escucha comandos en el puerto 8889 y, tras recibir `command`, envia el estado
 * a la IP del ultimo cliente en el puerto de telemetria (8890 por defecto).
 * Nunca ata ese puerto: solo envia, para no chocar con el receptor del
 * servidor.
 */
class TelloSimulator(
    private val bindHost: String = DEFAULT_HOST,
    private val commandPort: Int = DEFAULT_COMMAND_PORT,
    private val telemetryPort: Int = DEFAULT_TELEMETRY_PORT,
    private val stateIntervalMs: Long = DEFAULT_STATE_INTERVAL_MS,
    initialBatteryPercent: Int = DEFAULT_INITIAL_BATTERY,
) : Closeable {

    private val logger = LoggerFactory.getLogger(TelloSimulator::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean(false)

    @Volatile
    private var socket: DatagramSocket? = null

    @Volatile
    private var lastClient: SocketAddress? = null

    @Volatile
    private var sdkMode = false

    @Volatile
    private var battery = initialBatteryPercent.coerceIn(0, 100)

    @Volatile
    private var heightCm = 0

    @Volatile
    private var yawDegrees = 0

    @Volatile
    private var flying = false

    @Volatile
    private var flightTimeMillis = 0L

    val localCommandPort: Int
        get() = socket?.localPort ?: commandPort

    /** Abre el puerto y arranca los bucles de comando y estado. */
    fun start() {
        if (!running.compareAndSet(false, true)) return

        val datagram = try {
            DatagramSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(bindHost, commandPort))
            }
        } catch (exception: Exception) {
            running.set(false)
            throw SimulatorException(
                "No se pudo abrir el puerto UDP $commandPort del simulador: ${exception.message}",
                exception,
            )
        }

        socket = datagram
        scope.launch { receiveLoop(datagram) }
        scope.launch { stateLoop() }
        logger.info(
            "Simulador Tello escuchando en {}:{} (telemetria al puerto {})",
            bindHost,
            datagram.localPort,
            telemetryPort,
        )
    }

    private suspend fun receiveLoop(datagram: DatagramSocket) {
        val buffer = ByteArray(MAX_COMMAND_BYTES)

        while (currentCoroutineContext().isActive) {
            val packet = DatagramPacket(buffer, buffer.size)

            try {
                datagram.receive(packet)
            } catch (exception: SocketException) {
                if (!datagram.isClosed) {
                    logger.warn("Simulador detenido: {}", exception.message)
                }
                break
            } catch (exception: IOException) {
                logger.warn("Error leyendo comandos del simulador: {}", exception.message)
                continue
            }

            val command = String(
                packet.data,
                packet.offset,
                packet.length,
                StandardCharsets.US_ASCII,
            ).trim()

            lastClient = packet.socketAddress
            logger.debug("Simulador recibe '{}' de {}", command, packet.socketAddress)
            handleCommand(command, packet.socketAddress)
        }
    }

    private fun handleCommand(command: String, address: SocketAddress) {
        val parts = command.split(WHITESPACE).filter { it.isNotEmpty() }
        if (parts.isEmpty()) {
            respond("error empty command", address)
            return
        }

        when (parts[0].lowercase()) {
            "command" -> {
                sdkMode = true
                respond("ok", address)
            }

            "battery?" -> respond(battery.toString(), address)

            "takeoff" -> {
                if (flying) {
                    respond("error already flying", address)
                } else {
                    flying = true
                    heightCm = 0
                    flightTimeMillis = 0L
                    respond("ok", address)
                }
            }

            "land" -> {
                flying = false
                heightCm = 0
                respond("ok", address)
            }

            "emergency" -> {
                flying = false
                heightCm = 0
                respond("ok", address)
            }

            "up" -> respond(moveVertically(parts, upwards = true), address)
            "down" -> respond(moveVertically(parts, upwards = false), address)
            "left", "right", "forward", "back" -> respond(validateDistance(parts), address)
            "cw" -> respond(rotate(parts, clockwise = true), address)
            "ccw" -> respond(rotate(parts, clockwise = false), address)
            "streamon", "streamoff" -> respond("ok", address)
            else -> respond("error unknown command", address)
        }
    }

    private fun moveVertically(parts: List<String>, upwards: Boolean): String {
        val value = parts.getOrNull(1)?.toIntOrNull()
            ?: return "error invalid distance"
        if (value !in MIN_DISTANCE_CM..MAX_DISTANCE_CM) {
            return "error invalid distance"
        }

        heightCm = if (upwards) {
            (heightCm + value).coerceAtMost(MAX_HEIGHT_CM)
        } else {
            (heightCm - value).coerceAtLeast(0)
        }
        return "ok"
    }

    private fun validateDistance(parts: List<String>): String {
        val value = parts.getOrNull(1)?.toIntOrNull()
            ?: return "error invalid distance"
        return if (value in MIN_DISTANCE_CM..MAX_DISTANCE_CM) "ok" else "error invalid distance"
    }

    private fun rotate(parts: List<String>, clockwise: Boolean): String {
        val value = parts.getOrNull(1)?.toIntOrNull()
            ?: return "error invalid rotation"
        if (value !in MIN_ROTATION_DEGREES..MAX_ROTATION_DEGREES) {
            return "error invalid rotation"
        }

        yawDegrees = if (clockwise) {
            (yawDegrees + value) % 360
        } else {
            (yawDegrees - value + 360) % 360
        }
        return "ok"
    }

    private suspend fun stateLoop() {
        var tick = 0

        while (currentCoroutineContext().isActive) {
            delay(stateIntervalMs)
            tick++

            if (flying) {
                flightTimeMillis += stateIntervalMs
                if (heightCm < TAKEOFF_TARGET_HEIGHT_CM) {
                    heightCm = (heightCm + HEIGHT_STEP_CM).coerceAtMost(TAKEOFF_TARGET_HEIGHT_CM)
                }
            }

            if (tick % BATTERY_TICK_EVERY == 0 && battery > 0) {
                battery--
            }

            if (sdkMode) {
                sendState()
            }
        }
    }

    private fun sendState() {
        val datagram = socket ?: return
        val client = lastClient as? InetSocketAddress ?: return

        val bytes = buildState().toByteArray(StandardCharsets.US_ASCII)
        val packet = DatagramPacket(bytes, bytes.size, client.address, telemetryPort)

        runCatching { datagram.send(packet) }
            .onFailure { logger.debug("No se pudo enviar telemetria: {}", it.message) }
    }

    private fun buildState(): String {
        val temperature = DEFAULT_TEMPERATURE

        return "pitch:0;roll:0;yaw:$yawDegrees;vgx:0;vgy:0;vgz:0;" +
            "templ:${temperature - 1};temph:$temperature;tof:10;h:$heightCm;" +
            "bat:$battery;baro:0.0;time:${(flightTimeMillis / 1000).toInt()};" +
            "agx:0.0;agy:0.0;agz:-999.0;"
    }

    private fun respond(text: String, address: SocketAddress) {
        val datagram = socket ?: return
        val bytes = text.toByteArray(StandardCharsets.US_ASCII)

        runCatching { datagram.send(DatagramPacket(bytes, bytes.size, address)) }
            .onFailure { logger.debug("No se pudo responder '{}': {}", text, it.message) }
    }

    override fun close() {
        running.set(false)
        runCatching { socket?.close() }
        socket = null
        scope.cancel()
    }

    companion object {
        const val DEFAULT_HOST = "127.0.0.1"
        const val DEFAULT_COMMAND_PORT = 8889
        const val DEFAULT_TELEMETRY_PORT = 8890
        const val DEFAULT_STATE_INTERVAL_MS = 500L
        const val DEFAULT_INITIAL_BATTERY = 87

        private const val MAX_COMMAND_BYTES = 256
        private const val MIN_DISTANCE_CM = 20
        private const val MAX_DISTANCE_CM = 500
        private const val MIN_ROTATION_DEGREES = 1
        private const val MAX_ROTATION_DEGREES = 360
        private const val MAX_HEIGHT_CM = 500
        private const val TAKEOFF_TARGET_HEIGHT_CM = 100
        private const val HEIGHT_STEP_CM = 5
        private const val BATTERY_TICK_EVERY = 20
        private const val DEFAULT_TEMPERATURE = 62

        private val WHITESPACE = Regex("\\s+")
    }
}
