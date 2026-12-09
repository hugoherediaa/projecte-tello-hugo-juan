package com.tello.missioncontrol.client.tcp

import com.tello.missioncontrol.client.ClientConfig
import com.tello.missioncontrol.client.ClientException
import com.tello.missioncontrol.client.ConnectionClosedException
import com.tello.missioncontrol.shared.protocol.MessageType
import com.tello.missioncontrol.shared.protocol.ProtocolCodec
import com.tello.missioncontrol.shared.protocol.ProtocolException
import com.tello.missioncontrol.shared.protocol.ProtocolMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import org.slf4j.LoggerFactory
import java.io.BufferedInputStream
import java.io.BufferedWriter
import java.io.IOException
import java.io.OutputStreamWriter
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Canal de control TCP/TLS.
 *
 * Mantiene el socket, el framing por lineas, la escritura serializada, la
 * correlacion de peticiones y un heartbeat con `PING`. Los mensajes que no son
 * respuesta a una peticion se publican en [events].
 */
class ControlChannel(
    private val config: ClientConfig,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : AutoCloseable {

    private val logger = LoggerFactory.getLogger(ControlChannel::class.java)
    private val writeMutex = Mutex()
    private val stopped = AtomicBoolean(false)
    private val closed = CompletableDeferred<Unit>()
    private val tracker = RequestTracker { message -> send(message) }

    private val _events = MutableSharedFlow<ProtocolMessage>(extraBufferCapacity = 64)
    val events: SharedFlow<ProtocolMessage> = _events.asSharedFlow()

    @Volatile
    private var socket: Socket? = null

    @Volatile
    private var writer: BufferedWriter? = null

    private var readerJob: Job? = null
    private var heartbeatJob: Job? = null

    val isConnected: Boolean
        get() = !stopped.get() && socket != null

    /** Abre la conexion y lanza los bucles de lectura y heartbeat. */
    suspend fun connect() {
        if (stopped.get()) {
            throw ConnectionClosedException("El canal ya esta cerrado.")
        }
        if (socket != null) {
            return
        }

        val opened = SocketFactory.open(config)
        val output = try {
            BufferedWriter(OutputStreamWriter(opened.getOutputStream(), StandardCharsets.UTF_8))
        } catch (exception: IOException) {
            runCatching { opened.close() }
            throw ConnectionClosedException("No se pudo preparar la salida: ${exception.message}", exception)
        }

        socket = opened
        writer = output
        readerJob = scope.launch { readLoop(opened) }
        heartbeatJob = scope.launch { heartbeatLoop() }

        logger.info(
            "Conectado a {}:{} (TLS={})",
            config.serverHost,
            config.effectivePort,
            config.tlsEnabled,
        )
    }

    suspend fun request(
        type: MessageType,
        payload: JsonObject = JsonObject(emptyMap()),
        sessionToken: String? = null,
        timeoutMs: Long = config.requestTimeoutMs,
    ): ProtocolMessage = tracker.request(type, payload, sessionToken, timeoutMs)

    suspend fun send(message: ProtocolMessage) {
        val output = writer ?: throw ConnectionClosedException()

        val line = ProtocolCodec.encode(message)
        writeMutex.withLock {
            try {
                output.write(line)
                output.write("\n")
                output.flush()
            } catch (exception: IOException) {
                throw ConnectionClosedException(
                    "No se pudo escribir al servidor: ${exception.message}",
                    exception,
                )
            }
        }
    }

    suspend fun awaitClosed() {
        closed.await()
    }

    private suspend fun readLoop(activeSocket: Socket) {
        try {
            val reader = BoundedLineReader(BufferedInputStream(activeSocket.getInputStream()))

            while (currentCoroutineContext().isActive) {
                val line = try {
                    reader.readLine()
                } catch (exception: LineTooLongException) {
                    throw ClientException("El servidor envio una linea demasiado larga.")
                }

                if (line == null) {
                    break
                }
                if (line.isBlank()) {
                    continue
                }

                val message = try {
                    ProtocolCodec.decode(line)
                } catch (exception: ProtocolException) {
                    logger.warn("Mensaje invalido del servidor: {}", exception.message)
                    continue
                }

                tracker.complete(message)

                _events.emit(message)
            }
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            logger.debug("Fin de la lectura del servidor: {}", exception.message)
        } finally {
            shutdown(ConnectionClosedException("El servidor cerro la conexion."))
        }
    }

    private suspend fun heartbeatLoop() {
        while (currentCoroutineContext().isActive) {
            delay(config.heartbeatIntervalSeconds * 1_000)

            if (!currentCoroutineContext().isActive) {
                break
            }

            try {
                send(
                    ProtocolMessage(
                        type = MessageType.PING,
                        requestId = UUID.randomUUID().toString(),
                    ),
                )
            } catch (exception: Exception) {
                if (currentCoroutineContext().isActive) {
                    logger.warn("No se pudo enviar PING: {}", exception.message)
                }
                break
            }
        }
    }

    private fun shutdown(cause: Throwable) {
        if (!stopped.compareAndSet(false, true)) {
            return
        }

        socket?.let { runCatching { it.close() } }
        socket = null
        writer = null

        readerJob?.cancel()
        heartbeatJob?.cancel()

        tracker.failAll(cause)
        closed.complete(Unit)
    }

    override fun close() {
        shutdown(ConnectionClosedException("Conexion cerrada por el cliente."))
    }
}
