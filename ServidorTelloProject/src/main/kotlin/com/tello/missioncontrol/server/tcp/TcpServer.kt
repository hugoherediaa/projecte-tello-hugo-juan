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
import javax.net.ServerSocketFactory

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
    /** Fabrica del socket de escucha: por defecto TCP plano, o TLS si se inyecta. */
    private val socketFactory: ServerSocketFactory = ServerSocketFactory.getDefault(),
    private val listenHost: String = config.tcpHost,
    private val listenPort: Int = config.tcpPort,
    /** Aviso de cierre de una conexion autenticada (cola y turnos). */
    private val closeListener: SessionCloseListener? = null,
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
                socketFactory.createServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(listenHost, listenPort))
                }
            }
        } catch (exception: Exception) {
            started.completeExceptionally(exception)
            throw exception
        }

        serverSocket = socket
        started.complete(socket.localPort)
        logger.info(
            "Servidor TCP escuchando en {}:{} ({})",
            listenHost,
            socket.localPort,
            if (secureChannel) "TLS" else "plano",
        )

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
                        closeListener = closeListener,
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
