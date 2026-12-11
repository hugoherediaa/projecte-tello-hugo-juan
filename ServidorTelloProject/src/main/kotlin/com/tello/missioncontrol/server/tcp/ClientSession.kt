package com.tello.missioncontrol.server.tcp

import com.tello.missioncontrol.server.authentication.LoginAttemptTracker
import com.tello.missioncontrol.server.security.TokenService
import com.tello.missioncontrol.shared.models.ErrorCode
import com.tello.missioncontrol.shared.models.ServerError
import com.tello.missioncontrol.shared.protocol.ErrorPayload
import com.tello.missioncontrol.shared.protocol.MessageType
import com.tello.missioncontrol.shared.protocol.ProtocolCodec
import com.tello.missioncontrol.shared.protocol.ProtocolConstants
import com.tello.missioncontrol.shared.protocol.ProtocolException
import com.tello.missioncontrol.shared.protocol.ProtocolMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.slf4j.LoggerFactory
import java.io.BufferedInputStream
import java.io.BufferedWriter
import java.io.IOException
import java.io.OutputStreamWriter
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.UUID

/** Conexion atendida por una corrutina propia. */
class ClientSession(
    val socket: Socket,
    private val registry: SessionRegistry,
    private val dispatcher: MessageDispatcher,
    private val idleTimeoutSeconds: Int,
    val secureChannel: Boolean,
    private val tokenService: TokenService,
    maxLoginAttempts: Int,
    private val closeListener: SessionCloseListener? = null,
) {
    val id: String = UUID.randomUUID().toString()
    val shortId: String
        get() = id.take(8)

    private val logger = LoggerFactory.getLogger(ClientSession::class.java)
    private val writeMutex = Mutex()
    private val remoteAddress: String = socket.remoteSocketAddress?.toString() ?: "desconocido"
    private val loginAttempts = LoginAttemptTracker(maxLoginAttempts)

    /** Usuario autenticado en esta conexion, o null si todavia no ha hecho login. */
    var authenticatedUsername: String? = null
        private set

    val isAuthenticated: Boolean
        get() = authenticatedUsername != null

    val isLoginBlocked: Boolean
        get() = loginAttempts.isBlocked

    /** Pide a la corrutina de la conexion que termine tras el mensaje actual. */
    var closeRequested: Boolean = false
        private set

    private val reader: BoundedLineReader by lazy {
        BoundedLineReader(BufferedInputStream(socket.getInputStream()))
    }
    private val writer: BufferedWriter by lazy {
        BufferedWriter(OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))
    }

    suspend fun run() {
        logger.info("Cliente conectado id={} remote={}", shortId, remoteAddress)

        try {
            if (idleTimeoutSeconds > 0) {
                socket.soTimeout = idleTimeoutSeconds * 1000
            }

            while (currentCoroutineContext().isActive) {
                val line = try {
                    reader.readLine()
                } catch (exception: LineTooLongException) {
                    logger.warn(
                        "Cliente {} envio una linea de mas de {} bytes",
                        shortId,
                        ProtocolConstants.MAX_MESSAGE_BYTES,
                    )
                    trySendError(
                        code = ErrorCode.MESSAGE_TOO_LARGE,
                        message = "La linea supera el maximo permitido.",
                    )
                    break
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
                    sendError(
                        code = exception.code,
                        message = exception.message ?: "Mensaje invalido.",
                        requestId = exception.requestId,
                    )
                    continue
                }

                if (message.requestId == null) {
                    sendError(
                        code = ErrorCode.MALFORMED_MESSAGE,
                        message = "Falta el campo requestId.",
                    )
                    continue
                }

                dispatcher.dispatch(this, message)

                if (closeRequested) {
                    break
                }
            }
        } catch (exception: SocketTimeoutException) {
            logger.info("Cliente {} cerrado por inactividad ({} s)", shortId, idleTimeoutSeconds)
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: IOException) {
            logger.info("Cliente {} desconectado: {}", shortId, exception.message)
        } catch (exception: Exception) {
            logger.error("Error inesperado en el cliente {}", shortId, exception)
        } finally {
            // Revocar antes de salir del registro: cuando activeCount llega a 0
            // el token ya no es valido.
            val username = authenticatedUsername
            if (username != null) {
                registry.unbindUsername(this)
            }
            tokenService.revokeByConnection(id)
            if (username != null) {
                try {
                    closeListener?.onClosed(this)
                } catch (exception: Exception) {
                    logger.warn(
                        "Error notificando el cierre del cliente {}: {}",
                        shortId,
                        exception.message,
                    )
                }
            }
            registry.remove(this)
            close()
            logger.info("Cliente desconectado id={} remote={}", shortId, remoteAddress)
        }
    }

    suspend fun send(message: ProtocolMessage) {
        val line = ProtocolCodec.encode(message)

        writeMutex.withLock {
            writer.write(line)
            writer.write("\n")
            writer.flush()
        }
    }

    suspend fun sendError(
        code: ErrorCode,
        message: String,
        requestId: String? = null,
    ) {
        val payload = ProtocolCodec.encodePayload(
            ErrorPayload(ServerError(code = code, message = message)),
        )

        send(
            ProtocolMessage(
                type = MessageType.ERROR,
                requestId = requestId,
                payload = payload,
            ),
        )
    }

    /** Marca la conexion como autenticada y reinicia el contador de fallos. */
    fun markAuthenticated(username: String) {
        authenticatedUsername = username
        loginAttempts.reset()
        registry.bindUsername(this)
    }

    /** Suma un intento de login fallido y devuelve el total. */
    fun recordLoginFailure(): Int = loginAttempts.recordFailure()

    /** Solicita el cierre ordenado de la conexion al terminar el mensaje actual. */
    fun requestClose() {
        closeRequested = true
    }

    /** Cierra otra conexion del servidor, por ejemplo tras un login duplicado. */
    fun closeConnection(connectionId: String) {
        registry.closeById(connectionId)
    }

    private suspend fun trySendError(code: ErrorCode, message: String) {
        try {
            sendError(code = code, message = message)
        } catch (exception: IOException) {
            logger.debug("No se pudo enviar el error al cliente {}: {}", shortId, exception.message)
        }
    }

    fun close() {
        runCatching { socket.close() }
    }
}
