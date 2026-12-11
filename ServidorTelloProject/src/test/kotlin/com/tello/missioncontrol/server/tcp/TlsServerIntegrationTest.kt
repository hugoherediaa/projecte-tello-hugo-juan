package com.tello.missioncontrol.server.tcp

import com.tello.missioncontrol.server.ServerConfig
import com.tello.missioncontrol.server.authentication.AuthService
import com.tello.missioncontrol.server.authentication.UserRepository
import com.tello.missioncontrol.server.queue.TurnManager
import com.tello.missioncontrol.server.queue.TurnQueue
import com.tello.missioncontrol.server.security.PasswordHasher
import com.tello.missioncontrol.server.security.TlsConfig
import com.tello.missioncontrol.server.security.TokenService
import com.tello.missioncontrol.server.security.TurnTokenService
import com.tello.missioncontrol.shared.models.ErrorCode
import com.tello.missioncontrol.shared.models.ParticipantState
import com.tello.missioncontrol.shared.protocol.MessageType
import com.tello.missioncontrol.shared.protocol.ProtocolCodec
import com.tello.missioncontrol.shared.protocol.QueueUpdatePayload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class TlsServerIntegrationTest {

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
    fun `login y mensaje protegido sobre tls`() = runBlocking {
        val running = startServer(secure = true)

        TlsProtocolClient(running.port).use { client ->
            val result = client.login("demo", "demo")

            assertEquals("demo", result.username)
            assertEquals("demo", result.sessionToken.username)

            client.send(
                type = MessageType.QUEUE_STATUS,
                requestId = "protegido-tls",
                sessionToken = result.sessionToken.value,
            )

            val response = client.await(MessageType.QUEUE_UPDATE, "protegido-tls")
            val state = ProtocolCodec.decodePayload<QueueUpdatePayload>(response).session
            assertEquals("demo", state.username)
            assertEquals(ParticipantState.OBSERVING, state.state)
        }
    }

    @Test
    fun `login sobre canal plano se rechaza`() = runBlocking {
        val running = startServer(secure = false)

        PlainProtocolClient(running.port).use { client ->
            client.sendLogin("demo", "demo")

            assertEquals(ErrorCode.INVALID_COMMAND, client.readError().code)
        }
    }

    private suspend fun startServer(secure: Boolean): RunningServer {
        val config = ServerConfig(
            tcpHost = "127.0.0.1",
            tcpPort = 0,
            tcpIdleTimeoutSeconds = 45,
        )
        val registry = SessionRegistry()
        val tokenService = TokenService(ttlSeconds = 60)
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

        val server = if (secure) {
            val tlsConfig = TlsConfig.load(
                keystorePath = TlsTestSupport.resourcePath("/tls/test-keystore.p12"),
                keystoreType = "PKCS12",
                keystorePassword = TlsTestSupport.password,
            )
            TcpServer(
                config = config,
                dispatcher = dispatcher,
                tokenService = tokenService,
                registry = registry,
                secureChannel = true,
                socketFactory = tlsConfig.sslContext.serverSocketFactory,
                listenPort = 0,
            )
        } else {
            TcpServer(
                config = config,
                dispatcher = dispatcher,
                tokenService = tokenService,
                registry = registry,
                secureChannel = false,
                listenPort = 0,
            )
        }
        servers += server

        val job = CoroutineScope(Dispatchers.IO).launch { server.start() }
        jobs += job

        val port = withTimeout(5_000) { server.awaitStarted() }
        return RunningServer(server = server, port = port)
    }

    private data class RunningServer(
        val server: TcpServer,
        val port: Int,
    )
}
