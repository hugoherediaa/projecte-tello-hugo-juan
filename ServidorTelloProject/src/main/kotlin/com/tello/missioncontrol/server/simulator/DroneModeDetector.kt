package com.tello.missioncontrol.server.simulator

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets

/**
 * Comprueba si hay un Tello real escuchando en `host:port`.
 *
 * Envia `command` (entra en modo SDK) y espera `ok`. Cualquier timeout o error
 * de red se interpreta como "no hay dron disponible".
 */
class DroneModeDetector(
    private val host: String = DEFAULT_HOST,
    private val port: Int = DEFAULT_PORT,
    private val timeoutMs: Int = DEFAULT_TIMEOUT_MS,
) {

    private val logger = LoggerFactory.getLogger(DroneModeDetector::class.java)

    suspend fun isDroneAvailable(): Boolean = withContext(Dispatchers.IO) {
        val address = try {
            InetAddress.getByName(host)
        } catch (exception: IOException) {
            logger.warn("No se pudo resolver la IP del Tello '{}': {}", host, exception.message)
            return@withContext false
        }

        try {
            DatagramSocket().use { socket ->
                val payload = COMMAND.toByteArray(StandardCharsets.US_ASCII)
                socket.send(DatagramPacket(payload, payload.size, address, port))

                val deadline = System.currentTimeMillis() + timeoutMs
                val buffer = ByteArray(MAX_RESPONSE_BYTES)
                var available: Boolean? = null

                while (available == null) {
                    val remainingMs = deadline - System.currentTimeMillis()
                    if (remainingMs <= 0) {
                        logger.info(
                            "No hay Tello real en {}:{} (sin respuesta en {} ms); se usara el simulador",
                            host,
                            port,
                            timeoutMs,
                        )
                        break
                    }

                    socket.soTimeout = remainingMs.toInt().coerceAtLeast(1)
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        socket.receive(packet)
                    } catch (exception: SocketTimeoutException) {
                        logger.info(
                            "No hay Tello real en {}:{} ({}); se usara el simulador",
                            host,
                            port,
                            exception.message,
                        )
                        break
                    }

                    if (packet.address != address || packet.port != port) {
                        logger.debug(
                            "Ignorando datagrama de {}:{} durante la deteccion del Tello",
                            packet.address,
                            packet.port,
                        )
                        continue
                    }

                    val response = String(
                        packet.data,
                        packet.offset,
                        packet.length,
                        StandardCharsets.US_ASCII,
                    ).trim()

                    val ok = response.equals("ok", ignoreCase = true)
                    if (ok) {
                        logger.info("Tello real detectado en {}:{}", host, port)
                    } else {
                        logger.warn(
                            "Respuesta inesperada del Tello en {}:{}: '{}'",
                            host,
                            port,
                            response,
                        )
                    }
                    available = ok
                }

                available == true
            }
        } catch (exception: IOException) {
            logger.info(
                "No hay Tello real en {}:{} ({}); se usara el simulador",
                host,
                port,
                exception.message,
            )
            false
        }
    }

    companion object {
        const val DEFAULT_HOST = "192.168.10.1"
        const val DEFAULT_PORT = 8889
        const val DEFAULT_TIMEOUT_MS = 1_500

        private const val COMMAND = "command"
        private const val MAX_RESPONSE_BYTES = 256
    }
}
