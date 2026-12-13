package com.tello.missioncontrol.server.telemetry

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
import com.tello.missioncontrol.server.tcp.MessageDispatcher
import com.tello.missioncontrol.server.tcp.SessionCloseListener
import com.tello.missioncontrol.server.tcp.SessionRegistry
import com.tello.missioncontrol.server.tcp.TcpServer
import com.tello.missioncontrol.server.tcp.TcpTurnNotifier
import com.tello.missioncontrol.server.tcp.TlsProtocolClient
import com.tello.missioncontrol.server.tcp.TlsTestSupport
import com.tello.missioncontrol.shared.models.Telemetry
import com.tello.missioncontrol.shared.protocol.MessageType
import com.tello.missioncontrol.shared.protocol.ProtocolCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.time.Clock
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TelemetryBroadcasterTlsTest {

    private val servers = mutableListOf<TcpServer>()
    private val jobs = mutableListOf<Job>()
    private val turnManagers = mutableListOf<TurnManager>()
    private val broadcasters = mutableListOf<TelemetryBroadcaster>()

    @AfterTest
    fun tearDown() = runBlocking {
        broadcasters.forEach { broadcaster -> broadcaster.close() }
        servers.forEach { server -> server.close() }
        jobs.forEach { job -> job.cancelAndJoin() }
        turnManagers.forEach { manager -> manager.close() }
        broadcasters.clear()
        servers.clear()
        jobs.clear()
        turnManagers.clear()
    }

    @Test
    fun `solo las sesiones autenticadas reciben telemetria`() = runBlocking {
        val samples = MutableStateFlow<Telemetry?>(null)
        val running = startServer(samples)

        TlsProtocolClient(running.port).use { alice ->
            TlsProtocolClient(running.port).use { bob ->
                TlsProtocolClient(running.port).use { anonimo ->
                    alice.login("alice", PASSWORD)
                    bob.login("bob", PASSWORD)

                    val sample = sample(batteryPercent = 82)
                    samples.value = sample

                    val aliceMessage = alice.await(MessageType.TELEMETRY)
                    val bobMessage = bob.await(MessageType.TELEMETRY)

                    // La telemetria es un evento: no responde a ninguna peticion
                    // ni viaja ligada a un token de sesion.
                    assertNull(aliceMessage.requestId)
                    assertNull(aliceMessage.sessionToken)
                    assertEquals(
                        sample,
                        ProtocolCodec.decodePayload<Telemetry>(aliceMessage),
                    )
                    assertEquals(
                        sample,
                        ProtocolCodec.decodePayload<Telemetry>(bobMessage),
                    )

                    // El cliente sin login no debe haber recibido TELEMETRY: si
                    // la difusion lo incluyera, el siguiente mensaje leido seria
                    // TELEMETRY y no el PONG de su PING.
                    delay(200)
                    anonimo.send(MessageType.PING, "ping-anonimo")
                    assertEquals(MessageType.PONG, anonimo.read().type)
                }
            }
        }
    }

    private fun sample(batteryPercent: Int) = Telemetry(
        batteryPercent = batteryPercent,
        heightCm = 120,
        temperatureC = 61.5,
        speedCmS = 12.0,
        capturedAtEpochMs = System.currentTimeMillis(),
    )

    private suspend fun startServer(samples: MutableStateFlow<Telemetry?>): RunningServer {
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
                turnDurationMillis = 60_000L,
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

        val broadcaster = TelemetryBroadcaster(
            telemetry = samples,
            sessions = registry,
            intervalMs = BROADCAST_INTERVAL_MS,
        )
        broadcasters += broadcaster
        broadcaster.start()

        return RunningServer(port = port)
    }

    private fun testUserRepository(): UserRepository {
        val hasher = PasswordHasher()
        val users = listOf("alice", "bob").map { username ->
            UserFactory.create(username, PASSWORD, hasher)
        }

        return UserRepository.fromText(UsersFileCodec.encode(UsersFile(users = users)))
    }

    private data class RunningServer(
        val port: Int,
    )

    private companion object {
        const val PASSWORD = "secreto"
        const val BROADCAST_INTERVAL_MS = 25L
    }
}
