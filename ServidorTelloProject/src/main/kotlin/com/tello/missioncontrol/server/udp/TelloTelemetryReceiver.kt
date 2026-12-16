package com.tello.missioncontrol.server.udp

import com.tello.missioncontrol.shared.models.ErrorCode
import com.tello.missioncontrol.shared.models.Telemetry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.io.Closeable
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketException
import java.nio.charset.StandardCharsets

/**
 * Receptor continuo de telemetria del Tello en el puerto UDP 8890.
 *
 * Se usa un socket distinto al de comandos para que las respuestas `ok` y los
 * paquetes de estado no se mezclen. El ultimo estado y la ultima telemetria
 * normalizada se publican como [StateFlow].
 */
class TelloTelemetryReceiver(
    private val bindHost: String = DEFAULT_BIND_HOST,
    private val bindPort: Int = DEFAULT_PORT,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val acceptedAddress: InetAddress? = null,
) : Closeable {

    private val logger = LoggerFactory.getLogger(TelloTelemetryReceiver::class.java)
    private val started = CompletableDeferred<Int>()

    private val _state = MutableStateFlow<TelloState?>(null)
    val state: StateFlow<TelloState?> = _state.asStateFlow()

    private val _telemetry = MutableStateFlow<Telemetry?>(null)
    val telemetry: StateFlow<Telemetry?> = _telemetry.asStateFlow()

    @Volatile
    private var socket: DatagramSocket? = null

    @Volatile
    private var job: Job? = null

    /** Abre el puerto y arranca el bucle de recepcion. Es idempotente. */
    fun start(): Job {
        job?.let { return it }

        val datagram = try {
            DatagramSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(bindHost, bindPort))
            }
        } catch (exception: Exception) {
            throw TelloException(
                code = ErrorCode.DRONE_UNAVAILABLE,
                message = "No se pudo abrir el puerto UDP $bindPort para telemetria: ${exception.message}",
                cause = exception,
            )
        }

        socket = datagram
        started.complete(datagram.localPort)
        logger.info("Telemetria del Tello escuchando en {}:{}", bindHost, datagram.localPort)

        val receiverJob = scope.launch(Dispatchers.IO) { receiveLoop(datagram) }
        job = receiverJob
        return receiverJob
    }

    /** Puerto local real; util cuando se arranca con el puerto 0. */
    suspend fun awaitStarted(): Int = started.await()

    val localPort: Int?
        get() = socket?.localPort

    private suspend fun receiveLoop(datagram: DatagramSocket) {
        val buffer = ByteArray(MAX_PACKET_BYTES)

        while (currentCoroutineContext().isActive) {
            val packet = DatagramPacket(buffer, buffer.size)

            try {
                datagram.receive(packet)
            } catch (exception: SocketException) {
                if (!datagram.isClosed) {
                    logger.warn("Receptor de telemetria detenido: {}", exception.message)
                }
                break
            } catch (exception: IOException) {
                logger.warn("Error leyendo telemetria: {}", exception.message)
                continue
            }

            if (acceptedAddress != null && packet.address != acceptedAddress) {
                logger.debug(
                    "Ignorando telemetria de origen inesperado {}:{}",
                    packet.address,
                    packet.port,
                )
                continue
            }

            val text = String(packet.data, packet.offset, packet.length, StandardCharsets.US_ASCII).trim()
            val state = TelloState.parse(text)

            if (state == null) {
                logger.debug("Paquete de telemetria ignorado: '{}'", text)
                continue
            }

            _state.value = state
            state.toTelemetry()?.let { _telemetry.value = it }
        }
    }

    override fun close() {
        runCatching { socket?.close() }
        socket = null
        job?.cancel()
        job = null
    }

    companion object {
        const val DEFAULT_BIND_HOST = "0.0.0.0"
        const val DEFAULT_PORT = 8890

        private const val MAX_PACKET_BYTES = 2048
    }
}
