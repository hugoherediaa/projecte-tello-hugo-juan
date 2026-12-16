package com.tello.missioncontrol.server.udp

import com.tello.missioncontrol.shared.models.ErrorCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.Closeable
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets

/**
 * Cliente UDP del SDK del DJI Tello para enviar comandos al puerto 8889.
 *
 * El dron solo procesa un comando a la vez, asi que todas las peticiones se
 * serializan con un [Mutex]. Entre comando y comando se deja una pausa para no
 * saturar el firmware.
 */
class TelloCommandClient(
    host: String = DEFAULT_HOST,
    private val port: Int = DEFAULT_PORT,
    private val commandTimeoutMs: Int = DEFAULT_COMMAND_TIMEOUT_MS,
    private val takeoffLandTimeoutMs: Int = DEFAULT_TAKEOFF_LAND_TIMEOUT_MS,
    private val commandDelayMs: Long = DEFAULT_COMMAND_DELAY_MS,
) : Closeable {

    private val logger = LoggerFactory.getLogger(TelloCommandClient::class.java)
    private val address: InetAddress = InetAddress.getByName(host)
    private val socket = DatagramSocket()
    private val mutex = Mutex()

    val target: String = "$host:$port"

    /** Entra en modo SDK. Debe ser el primer comando que se envia. */
    suspend fun connect() {
        expectOk("command", send("command"))
    }

    /** Devuelve el porcentaje de bateria (0-100). */
    suspend fun battery(): Int {
        val response = send("battery?")

        return response.toIntOrNull()
            ?: throw TelloException(
                code = ErrorCode.DRONE_UNAVAILABLE,
                message = "Respuesta de bateria no valida: '$response'",
            )
    }

    suspend fun takeoff() {
        expectOk("takeoff", send("takeoff", takeoffLandTimeoutMs))
    }

    suspend fun land() {
        expectOk("land", send("land", takeoffLandTimeoutMs))
    }

    suspend fun emergency() {
        expectOk("emergency", send("emergency"))
    }

    /**
     * Envia un comando crudo del SDK y devuelve la respuesta del dron.
     *
     * Los comandos que empiezan por `error` se convierten en [TelloException].
     */
    suspend fun send(command: String, timeoutMs: Int = commandTimeoutMs): String = mutex.withLock {
        logger.debug("Enviando '{}' a {}", command, target)

        val response = withContext(Dispatchers.IO) {
            val payload = command.toByteArray(StandardCharsets.US_ASCII)

            try {
                socket.send(DatagramPacket(payload, payload.size, address, port))
            } catch (exception: IOException) {
                throw TelloException(
                    code = ErrorCode.DRONE_UNAVAILABLE,
                    message = "No se pudo enviar '$command' a $target: ${exception.message}",
                    cause = exception,
                )
            }

            val deadline = System.currentTimeMillis() + timeoutMs
            val buffer = ByteArray(MAX_RESPONSE_BYTES)

            while (System.currentTimeMillis() < deadline) {
                val remainingMs = deadline - System.currentTimeMillis()
                if (remainingMs <= 0) break

                socket.soTimeout = remainingMs.toInt().coerceAtLeast(1)
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (exception: SocketTimeoutException) {
                    break
                } catch (exception: IOException) {
                    throw TelloException(
                        code = ErrorCode.DRONE_UNAVAILABLE,
                        message = "Socket UDP no disponible: ${exception.message}",
                        cause = exception,
                    )
                }

                if (packet.address != address || packet.port != port) {
                    logger.debug(
                        "Ignorando datagrama de {}:{} mientras se espera respuesta a '{}'",
                        packet.address,
                        packet.port,
                        command,
                    )
                    continue
                }

                return@withContext String(
                    packet.data,
                    packet.offset,
                    packet.length,
                    StandardCharsets.US_ASCII,
                ).trim()
            }

            throw timeoutException(command, timeoutMs)
        }

        logger.debug("Respuesta a '{}': '{}'", command, response)

        if (response.startsWith("error", ignoreCase = true)) {
            throw TelloException(
                code = ErrorCode.INVALID_COMMAND,
                message = "El dron rechazo '$command': '$response'",
            )
        }

        if (commandDelayMs > 0) {
            delay(commandDelayMs)
        }

        response
    }

    private fun expectOk(command: String, response: String) {
        if (!response.equals("ok", ignoreCase = true)) {
            throw TelloException(
                code = ErrorCode.INVALID_COMMAND,
                message = "Respuesta inesperada a '$command': '$response'",
            )
        }
    }

    private fun timeoutException(
        command: String,
        timeoutMs: Int,
        cause: Throwable? = null,
    ): TelloException = TelloException(
        code = ErrorCode.COMMAND_TIMEOUT,
        message = "Tiempo de espera agotado (${timeoutMs} ms) esperando respuesta a '$command'",
        cause = cause,
    )

    override fun close() {
        runCatching { socket.close() }
    }

    companion object {
        const val DEFAULT_HOST = "192.168.10.1"
        const val DEFAULT_PORT = 8889
        const val DEFAULT_COMMAND_TIMEOUT_MS = 5_000
        const val DEFAULT_TAKEOFF_LAND_TIMEOUT_MS = 20_000
        const val DEFAULT_COMMAND_DELAY_MS = 500L

        private const val MAX_RESPONSE_BYTES = 1024
    }
}
