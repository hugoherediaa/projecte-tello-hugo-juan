package com.tello.missioncontrol.server.tcp

import com.tello.missioncontrol.server.ServerConfig
import com.tello.missioncontrol.server.security.TokenService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketException

/** Servidor TCP concurrente: una corrutina por conexion. */
class TcpServer(
    private val config: ServerConfig,
    private val dispatcher: MessageDispatcher,
    private val tokenService: TokenService,
    private val registry: SessionRegistry = SessionRegistry(),
    /**
     * Indica si este canal se considera seguro para aceptar `AUTH_LOGIN`.
     *
     * El canal TLS pasa `true`; el canal plano pasa `false` y rechaza el login.
     */
    private val secureChannel: Boolean = false,
) : AutoCloseable {

    private val logger = LoggerFactory.getLogger(TcpServer::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val started = CompletableDeferred<Int>()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var stopping = false

    val activeSessions: Int
        get() = registry.activeCount

    suspend fun start() {
        val socket = try {
            withContext(Dispatchers.IO) {
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(config.tcpHost, config.tcpPort))
                }
            }
        } catch (exception: Exception) {
            started.completeExceptionally(exception)
            throw exception
        }

        serverSocket = socket
        started.complete(socket.localPort)
        logger.info("Servidor TCP escuchando en {}:{}", config.tcpHost, socket.localPort)

        try {
            while (currentCoroutineContext().isActive) {
                val client = withContext(Dispatchers.IO) { socket.accept() }

                val session = try {
                    ClientSession(
                        socket = client,
                        registry = registry,
                        dispatcher = dispatcher,
                        idleTimeoutSeconds = config.tcpIdleTimeoutSeconds,
                        secureChannel = secureChannel,
                        tokenService = tokenService,
                        maxLoginAttempts = config.maxLoginAttempts,
                    )
                } catch (exception: IOException) {
                    logger.warn(
                        "No se pudo preparar el cliente {}: {}",
                        client.remoteSocketAddress,
                        exception.message,
                    )
                    runCatching { client.close() }
                    continue
                }

                registry.add(session)
                scope.launch { session.run() }
            }
        } catch (exception: SocketException) {
            if (stopping) {
                logger.info("Servidor TCP detenido")
            } else {
                logger.warn("El servidor TCP se ha detenido: {}", exception.message)
            }
        } finally {
            registry.closeAll()
            runCatching { socket.close() }
        }
    }

    suspend fun awaitStarted(): Int = started.await()

    override fun close() {
        stopping = true
        runCatching { serverSocket?.close() }
        scope.cancel()
    }
}
