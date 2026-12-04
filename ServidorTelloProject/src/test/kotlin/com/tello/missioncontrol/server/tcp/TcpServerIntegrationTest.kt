package com.tello.missioncontrol.server.tcp

import com.tello.missioncontrol.server.ServerConfig
import com.tello.missioncontrol.shared.models.Credentials
import com.tello.missioncontrol.shared.models.ErrorCode
import com.tello.missioncontrol.shared.models.ServerError
import com.tello.missioncontrol.shared.protocol.ErrorPayload
import com.tello.missioncontrol.shared.protocol.MessageType
import com.tello.missioncontrol.shared.protocol.ProtocolCodec
import com.tello.missioncontrol.shared.protocol.ProtocolConstants
import com.tello.missioncontrol.shared.protocol.ProtocolMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.Socket
import java.nio.charset.StandardCharsets
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TcpServerIntegrationTest {

    private val servers = mutableListOf<TcpServer>()
    private val jobs = mutableListOf<Job>()

    @AfterTest
    fun tearDown() = runBlocking {
        servers.forEach { server -> server.close() }
        jobs.forEach { job -> job.cancelAndJoin() }
        servers.clear()
        jobs.clear()
    }

    @Test
    fun `ping responde pong y mantiene la conexion`() = runBlocking {
        val running = startServer()

        TestClient(running.port).use { client ->
            client.send(MessageType.PING, "req-1")
            val first = client.read()
            assertEquals(MessageType.PONG, first.type)
            assertEquals("req-1", first.requestId)

            client.send(MessageType.PING, "req-2")
            val second = client.read()
            assertEquals(MessageType.PONG, second.type)
            assertEquals("req-2", second.requestId)
        }
    }

    @Test
    fun `varios clientes simultaneos`() = runBlocking {
        val running = startServer()

        TestClient(running.port).use { first ->
            TestClient(running.port).use { second ->
                first.send(MessageType.PING, "a")
                second.send(MessageType.PING, "b")

                assertEquals("a", first.read().requestId)
                assertEquals("b", second.read().requestId)

                awaitSessions(running.server, 2)
            }
        }

        awaitSessions(running.server, 0)
    }

    @Test
    fun `auth login devuelve not implemented`() = runBlocking {
        val running = startServer()

        TestClient(running.port).use { client ->
            client.send(
                type = MessageType.AUTH_LOGIN,
                requestId = "login-1",
                payload = ProtocolCodec.encodePayload(
                    Credentials(username = "hugo", password = "secreto"),
                ),
            )

            val error = client.readError()
            assertEquals(ErrorCode.NOT_IMPLEMENTED, error.code)
        }
    }

    @Test
    fun `tipo desconocido devuelve unsupported type`() = runBlocking {
        val running = startServer()

        TestClient(running.port).use { client ->
            client.sendRaw("""{"type":"NO_EXISTE","requestId":"req-x","payload":{}}""")

            val error = client.readError()
            assertEquals(ErrorCode.UNSUPPORTED_TYPE, error.code)
        }
    }

    @Test
    fun `json invalido devuelve malformed message`() = runBlocking {
        val running = startServer()

        TestClient(running.port).use { client ->
            client.sendRaw("{no es json}")

            val response = client.read()
            assertEquals(MessageType.ERROR, response.type)
            assertNull(response.requestId)
            assertEquals(
                ErrorCode.MALFORMED_MESSAGE,
                ProtocolCodec.decodePayload<ErrorPayload>(response).error.code,
            )
        }
    }

    @Test
    fun `mensaje sin request id devuelve malformed message`() = runBlocking {
        val running = startServer()

        TestClient(running.port).use { client ->
            client.sendRaw("""{"type":"PING","payload":{}}""")

            val response = client.read()
            assertEquals(MessageType.ERROR, response.type)
            assertNull(response.requestId)
            assertEquals(
                ErrorCode.MALFORMED_MESSAGE,
                ProtocolCodec.decodePayload<ErrorPayload>(response).error.code,
            )
        }
    }

    @Test
    fun `linea demasiado grande devuelve message too large y cierra`() = runBlocking {
        val running = startServer()

        TestClient(running.port).use { client ->
            client.sendRaw("x".repeat(ProtocolConstants.MAX_MESSAGE_BYTES + 1))

            val error = client.readError()
            assertEquals(ErrorCode.MESSAGE_TOO_LARGE, error.code)
            client.expectClosed()
        }
    }

    @Test
    fun `linea vacia se ignora`() = runBlocking {
        val running = startServer()

        TestClient(running.port).use { client ->
            client.sendRaw("")
            client.send(MessageType.PING, "req-vacio")

            val response = client.read()
            assertEquals(MessageType.PONG, response.type)
            assertEquals("req-vacio", response.requestId)
        }
    }

    @Test
    fun `mensaje de servidor a cliente devuelve unsupported type`() = runBlocking {
        val running = startServer()

        TestClient(running.port).use { client ->
            client.send(MessageType.AUTH_OK, "req-direccion")

            val error = client.readError()
            assertEquals(ErrorCode.UNSUPPORTED_TYPE, error.code)
        }
    }

    @Test
    fun `desconexion abrupta no tumba el servidor`() = runBlocking {
        val running = startServer()

        TestClient(running.port).use { client ->
            client.send(MessageType.PING, "req-antes")
            assertEquals(MessageType.PONG, client.read().type)
        }

        awaitSessions(running.server, 0)

        TestClient(running.port).use { client ->
            client.send(MessageType.PING, "req-despues")
            assertEquals(MessageType.PONG, client.read().type)
        }
    }

    @Test
    fun `timeout de inactividad cierra la conexion`() = runBlocking {
        val running = startServer(idleTimeoutSeconds = 1)

        TestClient(running.port).use { client ->
            client.expectClosed()
        }

        awaitSessions(running.server, 0)
    }

    private suspend fun startServer(idleTimeoutSeconds: Int = 45): RunningServer {
        val config = ServerConfig(
            tcpHost = "127.0.0.1",
            tcpPort = 0,
            tcpIdleTimeoutSeconds = idleTimeoutSeconds,
        )
        val server = TcpServer(config)
        servers += server

        val job = CoroutineScope(Dispatchers.IO).launch { server.start() }
        jobs += job

        val port = withTimeout(5_000) { server.awaitStarted() }
        return RunningServer(server = server, port = port)
    }

    private suspend fun awaitSessions(server: TcpServer, expected: Int) {
        withTimeout(2_000) {
            while (server.activeSessions != expected) {
                delay(20)
            }
        }
    }

    private data class RunningServer(
        val server: TcpServer,
        val port: Int,
    )

    private class TestClient(port: Int) : AutoCloseable {
        private val socket = Socket("127.0.0.1", port).apply {
            soTimeout = 5_000
        }
        private val reader = BufferedReader(
            InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8),
        )
        private val writer = BufferedWriter(
            OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8),
        )

        fun send(
            type: MessageType,
            requestId: String?,
            payload: JsonObject = JsonObject(emptyMap()),
        ) {
            sendRaw(
                ProtocolCodec.encode(
                    ProtocolMessage(
                        type = type,
                        requestId = requestId,
                        payload = payload,
                    ),
                ),
            )
        }

        fun sendRaw(line: String) {
            writer.write(line)
            writer.write("\n")
            writer.flush()
        }

        fun read(): ProtocolMessage {
            val line = reader.readLine() ?: error("El servidor cerro la conexion")
            return ProtocolCodec.decode(line)
        }

        fun readError(): ServerError {
            val message = read()
            assertEquals(MessageType.ERROR, message.type)
            return ProtocolCodec.decodePayload<ErrorPayload>(message).error
        }

        fun expectClosed() {
            try {
                assertNull(reader.readLine(), "Se esperaba que el servidor cerrara la conexion")
            } catch (exception: IOException) {
                // La conexion se ha cerrado de forma abrupta; tambien es valido.
            }
        }

        override fun close() {
            runCatching { socket.close() }
        }
    }
}
