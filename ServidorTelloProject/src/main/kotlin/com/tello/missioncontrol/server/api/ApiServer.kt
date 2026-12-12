package com.tello.missioncontrol.server.api

import com.sun.net.httpserver.HttpServer
import org.slf4j.LoggerFactory
import java.io.Closeable
import java.net.InetSocketAddress
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Servidor HTTP de solo lectura de la API.
 *
 * Escucha en [host]:[port] con un pool de hilos daemon propio. Con [port] = 0 el
 * sistema asigna un puerto libre, disponible en [boundPort] tras [start].
 *
 * Si [enabled] es falso, [start] no abre ningun puerto. [close] es idempotente y
 * libera el puerto y el executor.
 */
class ApiServer(
    private val host: String,
    private val port: Int,
    queueProvider: QueueStateProvider,
    historyProvider: HistoryProvider,
    telemetryProvider: TelemetryProvider,
    private val historyDefaultLimit: Int = DEFAULT_HISTORY_LIMIT,
    private val historyMaxLimit: Int = DEFAULT_HISTORY_MAX_LIMIT,
    private val enabled: Boolean = true,
    private val requestTimeoutMs: Long = DEFAULT_REQUEST_TIMEOUT_MS,
) : Closeable {

    init {
        require(host.isNotBlank()) { "El host de la API no puede estar vacio." }
        require(port in 0..MAX_PORT) { "El puerto de la API debe estar entre 0 y $MAX_PORT." }
        require(historyMaxLimit > 0) { "El limite maximo de historial debe ser positivo." }
        require(historyDefaultLimit in 1..historyMaxLimit) {
            "El limite por defecto debe estar entre 1 y $historyMaxLimit."
        }
        require(requestTimeoutMs > 0) { "El timeout de la API debe ser positivo." }
    }

    private val logger = LoggerFactory.getLogger(ApiServer::class.java)
    private val handler = ApiHandler(
        queueProvider = queueProvider,
        historyProvider = historyProvider,
        telemetryProvider = telemetryProvider,
        historyDefaultLimit = historyDefaultLimit,
        historyMaxLimit = historyMaxLimit,
        requestTimeoutMs = requestTimeoutMs,
    )
    private val lock = Any()

    private var server: HttpServer? = null
    private var executor: ExecutorService? = null

    /** Puerto real de escucha, o null si no esta arrancado o esta desactivado. */
    val boundPort: Int?
        get() = synchronized(lock) { server?.address?.port }

    /** Abre el puerto y empieza a atender peticiones. */
    fun start() {
        synchronized(lock) {
            if (!enabled || server != null) {
                return
            }

            val httpServer = HttpServer.create(InetSocketAddress(host, port), 0)
            val requestExecutor = Executors.newFixedThreadPool(
                THREADS,
                daemonThreadFactory(),
            )

            try {
                httpServer.createContext("/api/v1", handler)
                httpServer.createContext("/", handler)
                httpServer.executor = requestExecutor
                httpServer.start()
            } catch (exception: Exception) {
                runCatching { httpServer.stop(0) }
                requestExecutor.shutdownNow()
                throw exception
            }

            server = httpServer
            executor = requestExecutor
            logger.info("API REST escuchando en http://{}:{}/api/v1", host, httpServer.address.port)
        }
    }

    override fun close() {
        val (httpServer, requestExecutor) = synchronized(lock) {
            val current = server to executor
            server = null
            executor = null
            current
        }

        httpServer?.stop(0)

        requestExecutor?.let { current ->
            current.shutdownNow()
            runCatching { current.awaitTermination(CLOSE_TIMEOUT_SECONDS, TimeUnit.SECONDS) }
        }
    }

    private fun daemonThreadFactory(): ThreadFactory {
        val counter = AtomicInteger()
        return ThreadFactory { runnable ->
            Thread(runnable, "api-http-${counter.incrementAndGet()}").apply {
                isDaemon = true
            }
        }
    }

    companion object {
        const val DEFAULT_HISTORY_LIMIT = 50
        const val DEFAULT_HISTORY_MAX_LIMIT = 200
        const val DEFAULT_REQUEST_TIMEOUT_MS = 2_000L

        private const val MAX_PORT = 65_535
        private const val THREADS = 4
        private const val CLOSE_TIMEOUT_SECONDS = 1L
    }
}
