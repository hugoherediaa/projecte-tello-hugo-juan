package com.tello.missioncontrol.server.api

import com.tello.missioncontrol.server.history.TurnHistoryEntry as DomainTurnHistoryEntry
import com.tello.missioncontrol.server.history.TurnHistoryPage
import com.tello.missioncontrol.server.queue.QueueStateSnapshot
import com.tello.missioncontrol.server.telemetry.TelemetryMode
import com.tello.missioncontrol.server.telemetry.TelemetrySnapshot
import com.tello.missioncontrol.shared.models.QueueEntry
import com.tello.missioncontrol.shared.models.Telemetry
import com.tello.missioncontrol.shared.protocol.TurnEndReason
import kotlinx.coroutines.delay
import kotlinx.serialization.decodeFromString
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ApiServerTest {

    private val client = HttpClient.newHttpClient()
    private val servers = mutableListOf<ApiServer>()
    private val queueCalls = AtomicInteger()
    private val historyCalls = AtomicInteger()

    private var queueSnapshot: QueueStateSnapshot = emptyQueueSnapshot()
    private var historyEntries: List<DomainTurnHistoryEntry> = emptyList()
    private var telemetrySnapshot: TelemetrySnapshot = emptyTelemetrySnapshot()

    private lateinit var server: ApiServer

    @BeforeTest
    fun setUp() {
        server = newServer()
    }

    @AfterTest
    fun tearDown() {
        servers.forEach { current -> current.close() }
        servers.clear()
    }

    @Test
    fun `cola vacia responde ok`() {
        val response = get("/api/v1/queue")

        assertEquals(ApiHandler.STATUS_OK, response.statusCode())
        assertJsonHeaders(response)
        val body = decode<QueueResponse>(response.body())
        assertEquals(1_000, body.updatedAtEpochMs)
        assertNull(body.activePilot)
        assertTrue(body.waiting.isEmpty())
        assertEquals(1, queueCalls.get())
    }

    @Test
    fun `cola con piloto y espera`() {
        queueSnapshot = QueueStateSnapshot(
            entries = listOf(
                QueueEntry(username = "bob", position = 1, joinedAtEpochMs = 900),
                QueueEntry(username = "carol", position = 2, joinedAtEpochMs = 950),
            ),
            activePilotUsername = "alice",
            activeTurnEndsAtEpochMs = 61_000,
            activeSecondsRemaining = 42,
            updatedAtEpochMs = 1_000,
        )

        val response = get("/api/v1/queue")
        val body = decode<QueueResponse>(response.body())

        assertEquals("alice", body.activePilot?.username)
        assertEquals(61_000, body.activePilot?.turnEndsAtEpochMs)
        assertEquals(42, body.activePilot?.secondsRemaining)
        assertEquals(listOf(1, 2), body.waiting.map { it.position })
        assertEquals(listOf("bob", "carol"), body.waiting.map { it.username })
        assertFalse(response.body().contains("connectionId"))
        assertFalse(response.body().contains("token"))
        assertFalse(response.body().contains("TurnToken"))
    }

    @Test
    fun `historial vacio usa el limite por defecto`() {
        val response = get("/api/v1/history")

        assertEquals(ApiHandler.STATUS_OK, response.statusCode())
        val body = decode<HistoryResponse>(response.body())
        assertEquals(50, body.limit)
        assertEquals(0, body.total)
        assertTrue(body.entries.isEmpty())
        assertEquals(1, historyCalls.get())
    }

    @Test
    fun `historial con varias entradas respeta limit`() {
        historyEntries = listOf(
            historyEntry(turnId = "reciente", endedAtEpochMs = 70_000),
            historyEntry(turnId = "antiguo", endedAtEpochMs = 60_000),
        )

        val limited = get("/api/v1/history?limit=1")
        val limitedBody = decode<HistoryResponse>(limited.body())

        assertEquals(1, limitedBody.limit)
        assertEquals(2, limitedBody.total)
        assertEquals(listOf("reciente"), limitedBody.entries.map { it.turnId })
        assertEquals(ApiTurnEndReason.EXPIRED, limitedBody.entries.single().endReason)
        assertEquals(1, historyCalls.get())

        val all = get("/api/v1/history")
        val allBody = decode<HistoryResponse>(all.body())

        assertEquals(50, allBody.limit)
        assertEquals(listOf("reciente", "antiguo"), allBody.entries.map { it.turnId })
    }

    @Test
    fun `limit invalido devuelve 400`() {
        val invalidQueries = listOf(
            "?limit=",
            "?limit",
            "?limit=0",
            "?limit=-1",
            "?limit=abc",
            "?limit=%201",
            "?limit=1&limit=2",
            "?limit=201",
        )

        invalidQueries.forEach { query ->
            val response = get("/api/v1/history$query")

            assertEquals(ApiHandler.STATUS_BAD_REQUEST, response.statusCode(), "query=$query")
            assertJsonHeaders(response)
            assertEquals(
                ApiErrorCode.INVALID_QUERY,
                decode<ApiErrorResponse>(response.body()).error.code,
                "query=$query",
            )
        }

        assertEquals(0, historyCalls.get())
    }

    @Test
    fun `limit en el maximo se acepta y desconocidos se ignoran`() {
        val max = get("/api/v1/history?limit=200")
        assertEquals(ApiHandler.STATUS_OK, max.statusCode())
        assertEquals(200, decode<HistoryResponse>(max.body()).limit)

        val unknown = get("/api/v1/history?otro=1&foo=bar")
        assertEquals(50, decode<HistoryResponse>(unknown.body()).limit)

        val combined = get("/api/v1/history?otro=1&limit=2")
        assertEquals(2, decode<HistoryResponse>(combined.body()).limit)
        assertEquals(3, historyCalls.get())
    }

    @Test
    fun `telemetria reciente`() {
        telemetrySnapshot = TelemetrySnapshot(
            available = true,
            droneMode = TelemetryMode.SIMULATOR,
            telemetry = sample(capturedAtEpochMs = 1_000),
            ageMs = 350,
        )

        val response = get("/api/v1/telemetry")
        val body = decode<TelemetryResponse>(response.body())

        assertEquals(ApiHandler.STATUS_OK, response.statusCode())
        assertTrue(body.available)
        assertEquals(TelemetryMode.SIMULATOR, body.droneMode)
        assertEquals(87, body.telemetry?.batteryPercent)
        assertEquals(350, body.ageMs)
    }

    @Test
    fun `telemetria sin datos`() {
        val response = get("/api/v1/telemetry")
        val body = decode<TelemetryResponse>(response.body())

        assertEquals(ApiHandler.STATUS_OK, response.statusCode())
        assertFalse(body.available)
        assertNull(body.telemetry)
        assertNull(body.ageMs)
    }

    @Test
    fun `telemetria antigua conserva la muestra`() {
        val sample = sample(capturedAtEpochMs = 1_000)
        telemetrySnapshot = TelemetrySnapshot(
            available = false,
            droneMode = TelemetryMode.DISABLED,
            telemetry = sample,
            ageMs = 12_000,
        )

        val response = get("/api/v1/telemetry")
        val body = decode<TelemetryResponse>(response.body())

        assertFalse(body.available)
        assertEquals(TelemetryMode.DISABLED, body.droneMode)
        assertEquals(sample, body.telemetry)
        assertEquals(12_000, body.ageMs)
    }

    @Test
    fun `rutas desconocidas devuelven 404 json`() {
        val paths = listOf(
            "/",
            "/otra",
            "/api",
            "/api/v1",
            "/api/v1/otra",
            "/api/v1/queue/",
            "/api/v1/history/",
            "/api/v1/telemetry/",
        )

        paths.forEach { path ->
            val response = get(path)

            assertEquals(ApiHandler.STATUS_NOT_FOUND, response.statusCode(), "path=$path")
            assertJsonHeaders(response)
            assertEquals(
                ApiErrorCode.NOT_FOUND,
                decode<ApiErrorResponse>(response.body()).error.code,
                "path=$path",
            )
        }
    }

    @Test
    fun `metodos distintos de GET devuelven 405 con allow`() {
        listOf("POST", "PUT", "DELETE", "HEAD", "OPTIONS").forEach { method ->
            val response = get("/api/v1/queue", method = method)

            assertEquals(ApiHandler.STATUS_METHOD_NOT_ALLOWED, response.statusCode(), method)
            assertEquals(
                ApiHandler.METHOD_GET,
                response.headers().firstValue("Allow").orElse(null),
                method,
            )
            assertEquals(
                ApiHandler.CONTENT_TYPE_JSON,
                response.headers().firstValue("Content-Type").orElse(null),
                method,
            )
            assertEquals(
                ApiHandler.CACHE_CONTROL_NO_STORE,
                response.headers().firstValue("Cache-Control").orElse(null),
                method,
            )
        }
    }

    @Test
    fun `metodo no permitido en ruta desconocida sigue siendo 404`() {
        val response = get("/otra", method = "POST")

        assertEquals(ApiHandler.STATUS_NOT_FOUND, response.statusCode())
        assertEquals(
            ApiErrorCode.NOT_FOUND,
            decode<ApiErrorResponse>(response.body()).error.code,
        )
    }

    @Test
    fun `content length cuenta bytes utf8`() {
        queueSnapshot = QueueStateSnapshot(
            entries = listOf(
                QueueEntry(username = "josé🙂", position = 1, joinedAtEpochMs = 900),
            ),
            activePilotUsername = null,
            activeTurnEndsAtEpochMs = null,
            activeSecondsRemaining = null,
            updatedAtEpochMs = 1_000,
        )

        val response = get("/api/v1/queue")
        val bytes = response.body().toByteArray(StandardCharsets.UTF_8)

        assertTrue(response.body().contains("josé🙂"))
        assertEquals(
            bytes.size.toLong(),
            response.headers().firstValue("Content-Length").orElse(null)?.toLong(),
        )
    }

    @Test
    fun `bound port usa puerto libre y close es idempotente`() {
        val port = assertNotNull(server.boundPort)
        assertTrue(port > 0)

        server.close()
        server.close()

        assertNull(server.boundPort)
        ServerSocket().use { socket ->
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
            assertEquals(port, socket.localPort)
        }
    }

    @Test
    fun `desactivado no abre puerto`() {
        val port = freeTcpPort()
        val disabled = newServer(port = port, enabled = false)

        assertNull(disabled.boundPort)
        ServerSocket().use { socket ->
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
        }
    }

    @Test
    fun `varias peticiones concurrentes`() {
        val futures = (1..20).map { index ->
            val path = if (index % 2 == 0) "/api/v1/queue" else "/api/v1/telemetry"
            CompletableFuture.supplyAsync { get(path).statusCode() }
        }

        futures.forEach { future ->
            assertEquals(ApiHandler.STATUS_OK, future.get(10, TimeUnit.SECONDS))
        }
    }

    @Test
    fun `un proveedor lento no bloquea la cola`() {
        val slowServer = newServer(
            historyProvider = HistoryProvider {
                delay(1_000)
                TurnHistoryPage(total = 0, entries = emptyList())
            },
        )

        val slow = CompletableFuture.supplyAsync {
            get("/api/v1/history", server = slowServer).statusCode()
        }
        // Da tiempo a que la peticion lenta ocupe un hilo del pool.
        Thread.sleep(100)

        val started = System.nanoTime()
        val queue = get("/api/v1/queue")
        val elapsedMs = (System.nanoTime() - started) / 1_000_000

        assertEquals(ApiHandler.STATUS_OK, queue.statusCode())
        assertTrue(elapsedMs < 500, "La cola tardo $elapsedMs ms")
        assertEquals(ApiHandler.STATUS_OK, slow.get(5, TimeUnit.SECONDS))
    }

    @Test
    fun `timeout interno devuelve 503`() {
        val timeoutServer = newServer(
            requestTimeoutMs = 100,
            historyProvider = HistoryProvider {
                delay(2_000)
                TurnHistoryPage(total = 0, entries = emptyList())
            },
        )

        val response = get("/api/v1/history", server = timeoutServer)

        assertEquals(ApiHandler.STATUS_SERVICE_UNAVAILABLE, response.statusCode())
        assertEquals(
            ApiErrorCode.SERVICE_UNAVAILABLE,
            decode<ApiErrorResponse>(response.body()).error.code,
        )
    }

    @Test
    fun `error inesperado devuelve 500 sin detalles`() {
        val failingServer = newServer(
            queueProvider = QueueStateProvider { throw IllegalStateException("secreto interno") },
        )

        val response = get("/api/v1/queue", server = failingServer)

        assertEquals(ApiHandler.STATUS_INTERNAL_ERROR, response.statusCode())
        assertFalse(response.body().contains("secreto interno"))
        assertEquals(
            ApiErrorCode.INTERNAL_ERROR,
            decode<ApiErrorResponse>(response.body()).error.code,
        )
    }

    @Test
    fun `la cola responde aunque falle el historial`() {
        val mixedServer = newServer(
            historyProvider = HistoryProvider { throw IllegalStateException("historial roto") },
        )

        assertEquals(
            ApiHandler.STATUS_INTERNAL_ERROR,
            get("/api/v1/history", server = mixedServer).statusCode(),
        )
        assertEquals(
            ApiHandler.STATUS_OK,
            get("/api/v1/queue", server = mixedServer).statusCode(),
        )
    }

    private fun newServer(
        port: Int = 0,
        enabled: Boolean = true,
        requestTimeoutMs: Long = ApiServer.DEFAULT_REQUEST_TIMEOUT_MS,
        queueProvider: QueueStateProvider = QueueStateProvider {
            queueCalls.incrementAndGet()
            queueSnapshot
        },
        historyProvider: HistoryProvider = HistoryProvider { limit ->
            historyCalls.incrementAndGet()
            TurnHistoryPage(total = historyEntries.size, entries = historyEntries.take(limit))
        },
        telemetryProvider: TelemetryProvider = TelemetryProvider { telemetrySnapshot },
    ): ApiServer = ApiServer(
        host = "127.0.0.1",
        port = port,
        queueProvider = queueProvider,
        historyProvider = historyProvider,
        telemetryProvider = telemetryProvider,
        enabled = enabled,
        requestTimeoutMs = requestTimeoutMs,
    ).also { current ->
        current.start()
        servers += current
    }

    private fun get(
        path: String,
        method: String = "GET",
        server: ApiServer = this.server,
    ): HttpResponse<String> {
        val port = assertNotNull(server.boundPort, "El servidor no esta arrancado")
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path"))
            .method(method, HttpRequest.BodyPublishers.noBody())
            .build()
        return client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
    }

    private fun assertJsonHeaders(response: HttpResponse<String>) {
        assertEquals(
            ApiHandler.CONTENT_TYPE_JSON,
            response.headers().firstValue("Content-Type").orElse(null),
        )
        assertEquals(
            ApiHandler.CACHE_CONTROL_NO_STORE,
            response.headers().firstValue("Cache-Control").orElse(null),
        )
    }

    private inline fun <reified T> decode(body: String): T = ApiJson.json.decodeFromString(body)

    private fun emptyQueueSnapshot(): QueueStateSnapshot = QueueStateSnapshot(
        entries = emptyList(),
        activePilotUsername = null,
        activeTurnEndsAtEpochMs = null,
        activeSecondsRemaining = null,
        updatedAtEpochMs = 1_000,
    )

    private fun emptyTelemetrySnapshot(): TelemetrySnapshot = TelemetrySnapshot(
        available = false,
        droneMode = TelemetryMode.DISABLED,
        telemetry = null,
        ageMs = null,
    )

    private fun sample(capturedAtEpochMs: Long): Telemetry = Telemetry(
        batteryPercent = 87,
        heightCm = 100,
        temperatureC = 62.0,
        speedCmS = 0.0,
        capturedAtEpochMs = capturedAtEpochMs,
    )

    private fun historyEntry(turnId: String, endedAtEpochMs: Long): DomainTurnHistoryEntry =
        DomainTurnHistoryEntry(
            turnId = turnId,
            username = "alice",
            grantedAtEpochMs = endedAtEpochMs - 60_000,
            endedAtEpochMs = endedAtEpochMs,
            durationSeconds = 60,
            endReason = TurnEndReason.EXPIRED,
            nextPilotUsername = "bob",
        )

    private fun freeTcpPort(): Int =
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
}
