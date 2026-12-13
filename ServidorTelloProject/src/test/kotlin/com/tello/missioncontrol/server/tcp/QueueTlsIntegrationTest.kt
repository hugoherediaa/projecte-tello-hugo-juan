package com.tello.missioncontrol.server.tcp

import com.tello.missioncontrol.server.ServerConfig
import com.tello.missioncontrol.server.authentication.AuthService
import com.tello.missioncontrol.server.authentication.UserFactory
import com.tello.missioncontrol.server.authentication.UserRepository
import com.tello.missioncontrol.server.authentication.UsersFile
import com.tello.missioncontrol.server.authentication.UsersFileCodec
import com.tello.missioncontrol.server.queue.TurnManager
import com.tello.missioncontrol.server.queue.TurnQueue
import com.tello.missioncontrol.server.security.PasswordHasher
import com.tello.missioncontrol.server.security.TlsConfig
import com.tello.missioncontrol.server.security.TokenService
import com.tello.missioncontrol.server.security.TurnTokenService
import com.tello.missioncontrol.server.udp.DroneController
import com.tello.missioncontrol.shared.models.ErrorCode
import com.tello.missioncontrol.shared.models.FlightCommand
import com.tello.missioncontrol.shared.models.FlightOrder
import com.tello.missioncontrol.shared.models.FlightResult
import com.tello.missioncontrol.shared.models.ParticipantState
import com.tello.missioncontrol.shared.models.ServerError
import com.tello.missioncontrol.shared.models.Telemetry
import com.tello.missioncontrol.shared.models.TurnToken
import com.tello.missioncontrol.shared.protocol.MessageType
import com.tello.missioncontrol.shared.protocol.ProtocolCodec
import com.tello.missioncontrol.shared.protocol.ProtocolMessage
import com.tello.missioncontrol.shared.protocol.QueueUpdatePayload
import com.tello.missioncontrol.shared.protocol.TurnEndReason
import com.tello.missioncontrol.shared.protocol.TurnEndedPayload
import com.tello.missioncontrol.shared.protocol.TurnGrantedPayload
import com.tello.missioncontrol.shared.protocol.TurnReleasePayload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.slf4j.LoggerFactory
import java.time.Clock
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class QueueTlsIntegrationTest {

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
    fun `alice entra y recibe el turno`() = runBlocking {
        val running = startServer()

        TlsProtocolClient(running.port).use { alice ->
            val auth = alice.login("alice", PASSWORD)
            alice.send(MessageType.QUEUE_JOIN, "join-alice", sessionToken = auth.sessionToken.value)

            val token = turnToken(alice.await(MessageType.TURN_GRANTED))
            assertEquals("alice", token.username)
            assertEquals(60, token.sessionSeconds)

            val state = queueState(alice.await(MessageType.QUEUE_UPDATE, "join-alice"))
            assertEquals("alice", state.username)
            assertEquals(ParticipantState.PILOTING, state.state)
            assertEquals(60, state.sessionSecondsRemaining)
        }
    }

    @Test
    fun `bob entra y queda en posicion 2`() = runBlocking {
        val running = startServer()

        TlsProtocolClient(running.port).use { alice ->
            TlsProtocolClient(running.port).use { bob ->
                val aliceAuth = alice.login("alice", PASSWORD)
                alice.send(MessageType.QUEUE_JOIN, "join-alice", sessionToken = aliceAuth.sessionToken.value)
                alice.await(MessageType.TURN_GRANTED)
                alice.await(MessageType.QUEUE_UPDATE, "join-alice")

                val bobAuth = bob.login("bob", PASSWORD)
                bob.send(MessageType.QUEUE_JOIN, "join-bob", sessionToken = bobAuth.sessionToken.value)

                val state = queueState(bob.await(MessageType.QUEUE_UPDATE, "join-bob"))
                assertEquals("bob", state.username)
                assertEquals(ParticipantState.WAITING, state.state)
                assertEquals(2, state.queuePosition)
                assertEquals(60, state.estimatedWaitSeconds)
            }
        }
    }

    @Test
    fun `alice libera y bob recibe el turno`() = runBlocking {
        val running = startServer()

        TlsProtocolClient(running.port).use { alice ->
            TlsProtocolClient(running.port).use { bob ->
                val aliceAuth = alice.login("alice", PASSWORD)
                alice.send(MessageType.QUEUE_JOIN, "join-alice", sessionToken = aliceAuth.sessionToken.value)
                val aliceToken = turnToken(alice.await(MessageType.TURN_GRANTED))
                alice.await(MessageType.QUEUE_UPDATE, "join-alice")

                val bobAuth = bob.login("bob", PASSWORD)
                bob.send(MessageType.QUEUE_JOIN, "join-bob", sessionToken = bobAuth.sessionToken.value)
                bob.await(MessageType.QUEUE_UPDATE, "join-bob")

                alice.send(
                    type = MessageType.TURN_RELEASE,
                    requestId = "release-alice",
                    payload = ProtocolCodec.encodePayload(TurnReleasePayload(aliceToken.value)),
                    sessionToken = aliceAuth.sessionToken.value,
                )

                val aliceState = queueState(alice.await(MessageType.QUEUE_UPDATE, "release-alice"))
                assertEquals(ParticipantState.OBSERVING, aliceState.state)

                val bobToken = turnToken(bob.await(MessageType.TURN_GRANTED))
                assertEquals("bob", bobToken.username)

                // TURN_RELEASE no genera TURN_ENDED: el siguiente mensaje es PONG.
                alice.send(MessageType.PING, "ping-tras-liberar", sessionToken = aliceAuth.sessionToken.value)
                assertEquals(MessageType.PONG, alice.read().type)
            }
        }
    }

    @Test
    fun `bob desconecta y carol recibe el turno`() = runBlocking {
        val running = startServer()

        TlsProtocolClient(running.port).use { alice ->
            val carol = TlsProtocolClient(running.port)
            try {
                val bob = TlsProtocolClient(running.port)
                val aliceAuth = alice.login("alice", PASSWORD)
                alice.send(MessageType.QUEUE_JOIN, "join-alice", sessionToken = aliceAuth.sessionToken.value)
                val aliceToken = turnToken(alice.await(MessageType.TURN_GRANTED))
                alice.await(MessageType.QUEUE_UPDATE, "join-alice")

                val bobAuth = bob.login("bob", PASSWORD)
                bob.send(MessageType.QUEUE_JOIN, "join-bob", sessionToken = bobAuth.sessionToken.value)
                bob.await(MessageType.QUEUE_UPDATE, "join-bob")

                val carolAuth = carol.login("carol", PASSWORD)
                carol.send(MessageType.QUEUE_JOIN, "join-carol", sessionToken = carolAuth.sessionToken.value)
                carol.await(MessageType.QUEUE_UPDATE, "join-carol")

                alice.send(
                    type = MessageType.TURN_RELEASE,
                    requestId = "release-alice",
                    payload = ProtocolCodec.encodePayload(TurnReleasePayload(aliceToken.value)),
                    sessionToken = aliceAuth.sessionToken.value,
                )
                assertEquals("bob", turnToken(bob.await(MessageType.TURN_GRANTED)).username)

                bob.close()

                val carolToken = turnToken(carol.await(MessageType.TURN_GRANTED))
                assertEquals("carol", carolToken.username)
            } finally {
                carol.close()
            }
        }
    }

    @Test
    fun `join duplicado devuelve queue already joined`() = runBlocking {
        val running = startServer()

        TlsProtocolClient(running.port).use { alice ->
            TlsProtocolClient(running.port).use { bob ->
                val aliceAuth = alice.login("alice", PASSWORD)
                alice.send(MessageType.QUEUE_JOIN, "join-alice", sessionToken = aliceAuth.sessionToken.value)
                alice.await(MessageType.TURN_GRANTED)
                alice.await(MessageType.QUEUE_UPDATE, "join-alice")

                val bobAuth = bob.login("bob", PASSWORD)
                bob.send(MessageType.QUEUE_JOIN, "join-bob", sessionToken = bobAuth.sessionToken.value)
                bob.await(MessageType.QUEUE_UPDATE, "join-bob")

                bob.send(MessageType.QUEUE_JOIN, "join-bob-2", sessionToken = bobAuth.sessionToken.value)

                assertEquals(
                    ErrorCode.QUEUE_ALREADY_JOINED,
                    bob.readError().code,
                )
            }
        }
    }

    @Test
    fun `leave sin estar en cola devuelve queue empty`() = runBlocking {
        val running = startServer()

        TlsProtocolClient(running.port).use { bob ->
            val auth = bob.login("bob", PASSWORD)
            bob.send(MessageType.QUEUE_LEAVE, "leave-bob", sessionToken = auth.sessionToken.value)

            assertEquals(
                ErrorCode.QUEUE_EMPTY,
                bob.readError().code,
            )
        }
    }

    @Test
    fun `leave pilotando devuelve invalid command`() = runBlocking {
        val running = startServer()

        TlsProtocolClient(running.port).use { alice ->
            val auth = alice.login("alice", PASSWORD)
            alice.send(MessageType.QUEUE_JOIN, "join-alice", sessionToken = auth.sessionToken.value)
            alice.await(MessageType.TURN_GRANTED)
            alice.await(MessageType.QUEUE_UPDATE, "join-alice")

            alice.send(MessageType.QUEUE_LEAVE, "leave-alice", sessionToken = auth.sessionToken.value)

            assertEquals(
                ErrorCode.INVALID_COMMAND,
                alice.readError().code,
            )
        }
    }

    @Test
    fun `release con token invalido o ajeno devuelve error`() = runBlocking {
        val running = startServer()

        TlsProtocolClient(running.port).use { alice ->
            TlsProtocolClient(running.port).use { bob ->
                val aliceAuth = alice.login("alice", PASSWORD)
                alice.send(MessageType.QUEUE_JOIN, "join-alice", sessionToken = aliceAuth.sessionToken.value)
                val aliceToken = turnToken(alice.await(MessageType.TURN_GRANTED))
                alice.await(MessageType.QUEUE_UPDATE, "join-alice")

                alice.send(
                    type = MessageType.TURN_RELEASE,
                    requestId = "release-falso",
                    payload = ProtocolCodec.encodePayload(TurnReleasePayload("no-existe")),
                    sessionToken = aliceAuth.sessionToken.value,
                )
                assertEquals(
                    ErrorCode.INVALID_TOKEN,
                    alice.readError().code,
                )

                val bobAuth = bob.login("bob", PASSWORD)
                bob.send(MessageType.QUEUE_JOIN, "join-bob", sessionToken = bobAuth.sessionToken.value)
                bob.await(MessageType.QUEUE_UPDATE, "join-bob")

                bob.send(
                    type = MessageType.TURN_RELEASE,
                    requestId = "release-ajeno",
                    payload = ProtocolCodec.encodePayload(TurnReleasePayload(aliceToken.value)),
                    sessionToken = bobAuth.sessionToken.value,
                )
                assertEquals(
                    ErrorCode.NOT_YOUR_TURN,
                    bob.readError().code,
                )
            }
        }
    }

    @Test
    fun `flight order sin dron devuelve drone unavailable`() = runBlocking {
        val running = startServer()

        TlsProtocolClient(running.port).use { alice ->
            val auth = alice.login("alice", PASSWORD)
            alice.send(MessageType.QUEUE_JOIN, "join-alice", sessionToken = auth.sessionToken.value)
            val token = turnToken(alice.await(MessageType.TURN_GRANTED))
            alice.await(MessageType.QUEUE_UPDATE, "join-alice")

            alice.send(
                type = MessageType.FLIGHT_ORDER,
                requestId = "flight-valido",
                payload = ProtocolCodec.encodePayload(
                    FlightOrder(turnToken = token.value, command = FlightCommand.TAKEOFF),
                ),
                sessionToken = auth.sessionToken.value,
            )

            val result = flightResult(alice.await(MessageType.FLIGHT_RESULT, "flight-valido"))
            assertFalse(result.accepted)
            assertEquals(FlightCommand.TAKEOFF, result.command)
            assertEquals(ErrorCode.DRONE_UNAVAILABLE, result.error?.code)

            alice.send(
                type = MessageType.FLIGHT_ORDER,
                requestId = "flight-sin-token",
                payload = ProtocolCodec.encodePayload(
                    FlightOrder(turnToken = "no-existe", command = FlightCommand.LAND),
                ),
                sessionToken = auth.sessionToken.value,
            )
            assertEquals(
                ErrorCode.INVALID_TOKEN,
                alice.readError().code,
            )
        }
    }

    @Test
    fun `flight order aceptada se ejecuta en el dron`() = runBlocking {
        val drone = FakeDroneController(
            result = FlightResult(
                accepted = true,
                command = FlightCommand.UP,
                droneResponse = "ok",
                executedAtEpochMs = 1_000L,
            ),
        )
        val running = startServer(drone = drone)

        TlsProtocolClient(running.port).use { alice ->
            val (sessionToken, token) = alice.becomePilot()

            alice.send(
                type = MessageType.FLIGHT_ORDER,
                requestId = "flight-ok",
                payload = ProtocolCodec.encodePayload(
                    FlightOrder(
                        turnToken = token.value,
                        command = FlightCommand.UP,
                        value = 50,
                    ),
                ),
                sessionToken = sessionToken,
            )

            val result = flightResult(alice.await(MessageType.FLIGHT_RESULT, "flight-ok"))
            assertTrue(result.accepted)
            assertEquals(FlightCommand.UP, result.command)
            assertEquals("ok", result.droneResponse)
            assertEquals(listOf(50), drone.orders.map { order -> order.value })
        }
    }

    @Test
    fun `error del dron viaja en flight result`() = runBlocking {
        val drone = FakeDroneController(
            result = FlightResult(
                accepted = false,
                command = FlightCommand.LAND,
                error = ServerError(
                    code = ErrorCode.COMMAND_TIMEOUT,
                    message = "El dron no respondio a tiempo.",
                ),
                executedAtEpochMs = 1_000L,
            ),
        )
        val running = startServer(drone = drone)

        TlsProtocolClient(running.port).use { alice ->
            val (sessionToken, token) = alice.becomePilot()

            alice.send(
                type = MessageType.FLIGHT_ORDER,
                requestId = "flight-timeout",
                payload = ProtocolCodec.encodePayload(
                    FlightOrder(turnToken = token.value, command = FlightCommand.LAND),
                ),
                sessionToken = sessionToken,
            )

            val result = flightResult(alice.await(MessageType.FLIGHT_RESULT, "flight-timeout"))
            assertFalse(result.accepted)
            assertEquals(FlightCommand.LAND, result.command)
            assertEquals(ErrorCode.COMMAND_TIMEOUT, result.error?.code)
        }
    }

    @Test
    fun `excepcion del dron se convierte en internal error`() = runBlocking {
        val drone = FakeDroneController(failure = IllegalStateException("fallo simulado"))
        val running = startServer(drone = drone)

        TlsProtocolClient(running.port).use { alice ->
            val (sessionToken, token) = alice.becomePilot()

            alice.send(
                type = MessageType.FLIGHT_ORDER,
                requestId = "flight-crash",
                payload = ProtocolCodec.encodePayload(
                    FlightOrder(turnToken = token.value, command = FlightCommand.FORWARD, value = 30),
                ),
                sessionToken = sessionToken,
            )

            val result = flightResult(alice.await(MessageType.FLIGHT_RESULT, "flight-crash"))
            assertFalse(result.accepted)
            assertEquals(ErrorCode.INTERNAL_ERROR, result.error?.code)
            assertEquals(1, drone.orders.size)
        }
    }

    @Test
    fun `expiracion con turno corto concede al siguiente`() = runBlocking {
        val running = startServer(turnDurationMillis = 300)

        TlsProtocolClient(running.port).use { alice ->
            TlsProtocolClient(running.port).use { bob ->
                // Los dos hacen login antes de entrar en la cola para que el
                // handshake TLS no consuma el turno corto.
                val aliceAuth = alice.login("alice", PASSWORD)
                val bobAuth = bob.login("bob", PASSWORD)

                alice.send(MessageType.QUEUE_JOIN, "join-alice", sessionToken = aliceAuth.sessionToken.value)
                alice.await(MessageType.TURN_GRANTED)

                bob.send(MessageType.QUEUE_JOIN, "join-bob", sessionToken = bobAuth.sessionToken.value)
                bob.await(MessageType.QUEUE_UPDATE, "join-bob")

                val ended = ProtocolCodec.decodePayload<TurnEndedPayload>(
                    alice.await(MessageType.TURN_ENDED),
                )
                assertEquals(TurnEndReason.EXPIRED, ended.reason)
                assertEquals("bob", ended.nextPilotUsername)

                val bobToken = turnToken(bob.await(MessageType.TURN_GRANTED))
                assertEquals("bob", bobToken.username)
            }
        }
    }

    @Test
    fun `los logs no filtran tokens`() = runBlocking {
        val logger = LoggerFactory.getLogger(
            "com.tello.missioncontrol.server",
        ) as ch.qos.logback.classic.Logger
        val appender = ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>()
            .apply { start() }
        logger.addAppender(appender)

        try {
            val running = startServer()

            TlsProtocolClient(running.port).use { alice ->
                val auth = alice.login("alice", PASSWORD)
                alice.send(MessageType.QUEUE_JOIN, "join-logs", sessionToken = auth.sessionToken.value)
                val token = turnToken(alice.await(MessageType.TURN_GRANTED))
                alice.await(MessageType.QUEUE_UPDATE, "join-logs")

                alice.send(
                    type = MessageType.TURN_RELEASE,
                    requestId = "release-logs",
                    payload = ProtocolCodec.encodePayload(TurnReleasePayload(token.value)),
                    sessionToken = auth.sessionToken.value,
                )
                alice.await(MessageType.QUEUE_UPDATE, "release-logs")

                delay(100)
                val logs = appender.list.joinToString("\n") { event -> event.formattedMessage }

                assertFalse(logs.contains(auth.sessionToken.value), "El log filtra el token de sesion")
                assertFalse(logs.contains(token.value), "El log filtra el token de turno")
                assertTrue(logs.isNotEmpty(), "El test no ha capturado ningun log")
            }
        } finally {
            logger.detachAppender(appender)
        }
    }

    private suspend fun startServer(
        turnDurationMillis: Long = 60_000L,
        drone: DroneController? = null,
    ): RunningServer {
        val config = ServerConfig(
            tcpHost = "127.0.0.1",
            tcpPort = 0,
            tcpIdleTimeoutSeconds = 45,
        )
        val registry = SessionRegistry()
        val tokenService = TokenService(ttlSeconds = 60)
        val authService = AuthService(
            userRepository = testUserRepository(),
            passwordHasher = PasswordHasher(),
            tokenService = tokenService,
        )
        val turnManager = TurnManager(
            queue = TurnQueue(),
            turnTokens = TurnTokenService(
                turnDurationMillis = turnDurationMillis,
                clock = Clock.systemUTC(),
            ),
            notifier = TcpTurnNotifier(registry),
        )
        turnManagers += turnManager

        val closeListener = SessionCloseListener { session ->
            session.authenticatedUsername?.let { username ->
                turnManager.onDisconnected(username, session.id)
            }
        }
        val dispatcher = MessageDispatcher(
            authService = authService,
            tokenService = tokenService,
            turnManager = turnManager,
            droneProvider = { drone },
        )

        val tlsConfig = TlsConfig.load(
            keystorePath = TlsTestSupport.resourcePath("/tls/test-keystore.p12"),
            keystoreType = "PKCS12",
            keystorePassword = TlsTestSupport.password,
        )
        val server = TcpServer(
            config = config,
            dispatcher = dispatcher,
            tokenService = tokenService,
            registry = registry,
            secureChannel = true,
            socketFactory = tlsConfig.sslContext.serverSocketFactory,
            listenPort = 0,
            closeListener = closeListener,
        )
        servers += server

        val job = CoroutineScope(Dispatchers.IO).launch { server.start() }
        jobs += job

        val port = withTimeout(5_000) { server.awaitStarted() }
        return RunningServer(port = port)
    }

    private fun testUserRepository(): UserRepository {
        val hasher = PasswordHasher()
        val users = listOf("alice", "bob", "carol").map { username ->
            UserFactory.create(username, PASSWORD, hasher)
        }

        return UserRepository.fromText(UsersFileCodec.encode(UsersFile(users = users)))
    }

    private fun queueState(message: ProtocolMessage) =
        ProtocolCodec.decodePayload<QueueUpdatePayload>(message).session

    private fun turnToken(message: ProtocolMessage): TurnToken =
        ProtocolCodec.decodePayload<TurnGrantedPayload>(message).turnToken

    private fun flightResult(message: ProtocolMessage): FlightResult =
        ProtocolCodec.decodePayload<FlightResult>(message)

    /** Hace login a [username], entra en la cola y espera a ser el piloto. */
    private suspend fun TlsProtocolClient.becomePilot(
        username: String = "alice",
    ): Pair<String, TurnToken> {
        val auth = login(username, PASSWORD)
        send(MessageType.QUEUE_JOIN, "join-$username", sessionToken = auth.sessionToken.value)
        val token = turnToken(await(MessageType.TURN_GRANTED))
        await(MessageType.QUEUE_UPDATE, "join-$username")
        return auth.sessionToken.value to token
    }

    private data class RunningServer(
        val port: Int,
    )

    /** Dron de prueba: devuelve un resultado fijo o lanza el fallo configurado. */
    private class FakeDroneController(
        private val result: FlightResult? = null,
        private val failure: Exception? = null,
    ) : DroneController {

        private val telemetryState = MutableStateFlow<Telemetry?>(null)
        override val telemetry: StateFlow<Telemetry?> = telemetryState

        val orders = mutableListOf<FlightOrder>()

        override suspend fun connect() = Unit

        override suspend fun execute(order: FlightOrder): FlightResult {
            orders += order
            failure?.let { exception -> throw exception }
            return requireNotNull(result) {
                "FakeDroneController necesita un resultado o un fallo"
            }
        }

        override fun close() = Unit
    }

    private companion object {
        const val PASSWORD = "secreto"
    }
}
