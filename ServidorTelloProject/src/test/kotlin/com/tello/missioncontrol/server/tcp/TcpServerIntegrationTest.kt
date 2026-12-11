package com.tello.missioncontrol.server.tcp

import com.tello.missioncontrol.server.ServerConfig
import com.tello.missioncontrol.server.authentication.AuthService
import com.tello.missioncontrol.server.authentication.UserRepository
import com.tello.missioncontrol.server.queue.TurnManager
import com.tello.missioncontrol.server.queue.TurnQueue
import com.tello.missioncontrol.server.security.PasswordHasher
import com.tello.missioncontrol.server.security.TokenService
import com.tello.missioncontrol.server.security.TurnTokenService
import com.tello.missioncontrol.shared.models.AuthResult
import com.tello.missioncontrol.shared.models.Credentials
import com.tello.missioncontrol.shared.models.ErrorCode
import com.tello.missioncontrol.shared.models.ParticipantState
import com.tello.missioncontrol.shared.models.ServerError
import com.tello.missioncontrol.shared.protocol.ErrorPayload
import com.tello.missioncontrol.shared.protocol.MessageType
import com.tello.missioncontrol.shared.protocol.ProtocolCodec
import com.tello.missioncontrol.shared.protocol.ProtocolConstants
import com.tello.missioncontrol.shared.protocol.ProtocolMessage
import com.tello.missioncontrol.shared.protocol.QueueUpdatePayload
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
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TcpServerIntegrationTest {

    private val servers = mutableListOf<TcpServer>()
    private val jobs = mutableListOf<Job>()
    private val turnManagers = mutableListOf<TurnManager>()

    @AfterTest
    fun tearDown() = runBlocking {
        servers.forEach { server -> server.close() }
        jobs.forEach { job -> job.cancelAndJoin() }
        turnManagers.forEach { manager -> manager.close() }
        servers.clear()
        jobs.clear()
        turnManagers.clear()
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
    fun `login correcto devuelve auth ok con token`() = runBlocking {
        val running = startServer()

        TestClient(running.port).use { client ->
            val result = client.login()

            assertEquals("demo", result.username)
            assertEquals("demo", result.sessionToken.username)
            assertTrue(result.sessionToken.value.isNotBlank())
            assertTrue(result.sessionToken.expiresAtEpochMs > result.sessionToken.issuedAtEpochMs)
        }
    }

    @Test
    fun `contrasena incorrecta devuelve invalid credentials`() = runBlocking {
        val running = startServer()

        TestClient(running.port).use { client ->
            client.sendLogin(username = "demo", password = "mala", requestId = "login-ko")

            assertEquals(ErrorCode.INVALID_CREDENTIALS, client.readError().code)
        }
    }

    @Test
    fun `tres fallos cierran la conexion`() = runBlocking {
        val running = startServer()

        TestClient(running.port).use { client ->
            repeat(2) { index ->
                client.sendLogin(
                    username = "demo",
                    password = "mala",
                    requestId = "login-ko-$index",
                )
                assertEquals(ErrorCode.INVALID_CREDENTIALS, client.readError().code)
            }

            client.sendLogin(username = "demo", password = "mala", requestId = "login-ko-2")
            assertEquals(ErrorCode.INVALID_CREDENTIALS, client.readError().code)
            client.expectClosed()
        }
    }

    @Test
    fun `payload de auth login malformado no cuenta como intento`() = runBlocking {
        val running = startServer()

        TestClient(running.port).use { client ->
            client.send(
                type = MessageType.AUTH_LOGIN,
                requestId = "login-malformado",
                payload = JsonObject(emptyMap()),
            )

            assertEquals(ErrorCode.MALFORMED_MESSAGE, client.readError().code)

            client.send(MessageType.PING, "sigue-viva")
            assertEquals(MessageType.PONG, client.read().type)
        }
    }

    @Test
    fun `re-login devuelve invalid command`() = runBlocking {
        val running = startServer()

        TestClient(running.port).use { client ->
            client.login()
            client.sendLogin(username = "demo", password = "demo", requestId = "re-login")

            assertEquals(ErrorCode.INVALID_COMMAND, client.readError().code)
        }
    }

    @Test
    fun `login por canal no seguro devuelve invalid command`() = runBlocking {
        val running = startServer(secureChannel = false)

        TestClient(running.port).use { client ->
            client.sendLogin(username = "demo", password = "demo", requestId = "login-plano")

            assertEquals(ErrorCode.INVALID_COMMAND, client.readError().code)
        }
    }

    @Test
    fun `mensaje protegido sin token devuelve unauthenticated`() = runBlocking {
        val running = startServer()

        TestClient(running.port).use { client ->
            client.send(MessageType.QUEUE_STATUS, "sin-token")

            assertEquals(ErrorCode.UNAUTHENTICATED, client.readError().code)
        }
    }

    @Test
    fun `queue status con token valido devuelve queue update`() = runBlocking {
        val running = startServer()

        TestClient(running.port).use { client ->
            val result = client.login()

            client.send(
                type = MessageType.QUEUE_STATUS,
                requestId = "con-token",
                sessionToken = result.sessionToken.value,
            )

            val response = client.read()
            assertEquals(MessageType.QUEUE_UPDATE, response.type)
            assertEquals("con-token", response.requestId)
            val state = ProtocolCodec.decodePayload<QueueUpdatePayload>(response).session
            assertEquals("demo", state.username)
            assertEquals(ParticipantState.OBSERVING, state.state)
        }
    }

    @Test
    fun `token de otra conexion devuelve unauthenticated`() = runBlocking {
        val running = startServer()

        TestClient(running.port).use { first ->
            val result = first.login()

            TestClient(running.port).use { second ->
                second.send(
                    type = MessageType.QUEUE_STATUS,
                    requestId = "token-ajeno",
                    sessionToken = result.sessionToken.value,
                )

                assertEquals(ErrorCode.UNAUTHENTICATED, second.readError().code)
            }
        }
    }

    @Test
    fun `token caducado devuelve token expired`() = runBlocking {
        val clock = MutableClock(Instant.parse("2026-01-01T00:00:00Z"))
        val running = startServer(
            tokenService = TokenService(ttlSeconds = 60, clock = clock),
        )

        TestClient(running.port).use { client ->
            val result = client.login()

            clock.instant = clock.instant.plusSeconds(61)

            client.send(
                type = MessageType.QUEUE_STATUS,
                requestId = "token-caducado",
                sessionToken = result.sessionToken.value,
            )

            assertEquals(ErrorCode.TOKEN_EXPIRED, client.readError().code)
        }
    }

    @Test
    fun `desconexion invalida el token`() = runBlocking {
        val running = startServer()

        val token = TestClient(running.port).use { client ->
            client.login().sessionToken.value
        }

        awaitSessions(running.server, 0)

        TestClient(running.port).use { client ->
            client.send(
                type = MessageType.QUEUE_STATUS,
                requestId = "token-revocado",
                sessionToken = token,
            )

            assertEquals(ErrorCode.UNAUTHENTICATED, client.readError().code)
        }
    }

    @Test
    fun `login duplicado cierra la conexion anterior`() = runBlocking {
        val running = startServer()

        TestClient(running.port).use { first ->
            first.login(requestId = "login-1")

            TestClient(running.port).use { second ->
                second.login(requestId = "login-2")

                first.expectClosed()
            }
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

    private suspend fun startServer(
        idleTimeoutSeconds: Int = 45,
        secureChannel: Boolean = true,
        maxLoginAttempts: Int = 3,
        tokenService: TokenService = TokenService(ttlSeconds = 60),
    ): RunningServer {
        val config = ServerConfig(
            tcpHost = "127.0.0.1",
            tcpPort = 0,
            tcpIdleTimeoutSeconds = idleTimeoutSeconds,
            maxLoginAttempts = maxLoginAttempts,
        )
        val registry = SessionRegistry()
        val authService = AuthService(
            userRepository = UserRepository.fromClasspath(),
            passwordHasher = PasswordHasher(),
            tokenService = tokenService,
        )
        val turnManager = TurnManager(
            queue = TurnQueue(),
            turnTokens = TurnTokenService(turnDurationSeconds = 60),
            notifier = TcpTurnNotifier(registry),
        )
        turnManagers += turnManager
        val dispatcher = MessageDispatcher(
            authService = authService,
            tokenService = tokenService,
            turnManager = turnManager,
        )
        val server = TcpServer(
            config = config,
            dispatcher = dispatcher,
            tokenService = tokenService,
            registry = registry,
            secureChannel = secureChannel,
        )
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

    private class MutableClock(
        var instant: Instant,
    ) : Clock() {

        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = instant
    }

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
            sessionToken: String? = null,
        ) {
            sendRaw(
                ProtocolCodec.encode(
                    ProtocolMessage(
                        type = type,
                        requestId = requestId,
                        sessionToken = sessionToken,
                        payload = payload,
                    ),
                ),
            )
        }

        fun sendLogin(username: String, password: String, requestId: String) {
            send(
                type = MessageType.AUTH_LOGIN,
                requestId = requestId,
                payload = ProtocolCodec.encodePayload(Credentials(username, password)),
            )
        }

        fun login(
            username: String = "demo",
            password: String = "demo",
            requestId: String = "login",
        ): AuthResult {
            sendLogin(username, password, requestId)

            val message = read()
            assertEquals(MessageType.AUTH_OK, message.type)
            assertNull(message.sessionToken)

            return ProtocolCodec.decodePayload<AuthResult>(message)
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
