package com.tello.missioncontrol.server.tcp

import com.tello.missioncontrol.server.ServerConfig
import com.tello.missioncontrol.server.authentication.AuthService
import com.tello.missioncontrol.server.authentication.UserRepository
import com.tello.missioncontrol.server.security.PasswordHasher
import com.tello.missioncontrol.server.security.TlsConfig
import com.tello.missioncontrol.server.security.TokenService
import com.tello.missioncontrol.shared.models.AuthResult
import com.tello.missioncontrol.shared.models.Credentials
import com.tello.missioncontrol.shared.models.ErrorCode
import com.tello.missioncontrol.shared.models.ServerError
import com.tello.missioncontrol.shared.protocol.ErrorPayload
import com.tello.missioncontrol.shared.protocol.MessageType
import com.tello.missioncontrol.shared.protocol.ProtocolCodec
import com.tello.missioncontrol.shared.protocol.ProtocolMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TlsServerIntegrationTest {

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
    fun `login y mensaje protegido sobre tls`() = runBlocking {
        val running = startServer(secure = true)

        TlsTestClient(running.port, clientContext()).use { client ->
            val result = client.login()

            assertEquals("demo", result.username)
            assertEquals("demo", result.sessionToken.username)

            client.send(
                type = MessageType.QUEUE_STATUS,
                requestId = "protegido-tls",
                sessionToken = result.sessionToken.value,
            )

            assertEquals(ErrorCode.NOT_IMPLEMENTED, client.readError().code)
        }
    }

    @Test
    fun `login sobre canal plano se rechaza`() = runBlocking {
        val running = startServer(secure = false)

        PlainTestClient(running.port).use { client ->
            client.sendLogin()

            assertEquals(ErrorCode.INVALID_COMMAND, client.readError().code)
        }
    }

    private suspend fun startServer(secure: Boolean): RunningServer {
        val config = ServerConfig(
            tcpHost = "127.0.0.1",
            tcpPort = 0,
            tcpIdleTimeoutSeconds = 45,
        )
        val tokenService = TokenService(ttlSeconds = 60)
        val authService = AuthService(
            userRepository = UserRepository.fromClasspath(),
            passwordHasher = PasswordHasher(),
            tokenService = tokenService,
        )
        val dispatcher = MessageDispatcher(
            authService = authService,
            tokenService = tokenService,
        )

        val server = if (secure) {
            val tlsConfig = TlsConfig.load(
                keystorePath = resourcePath("/tls/test-keystore.p12"),
                keystoreType = "PKCS12",
                keystorePassword = PASSWORD,
            )
            TcpServer(
                config = config,
                dispatcher = dispatcher,
                tokenService = tokenService,
                secureChannel = true,
                socketFactory = tlsConfig.sslContext.serverSocketFactory,
                listenPort = 0,
            )
        } else {
            TcpServer(
                config = config,
                dispatcher = dispatcher,
                tokenService = tokenService,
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

    private fun clientContext(): SSLContext {
        val trustStore = KeyStore.getInstance("PKCS12").apply {
            Files.newInputStream(resourcePath("/tls/test-truststore.p12")).use { stream ->
                load(stream, PASSWORD)
            }
        }
        val trustManagerFactory = TrustManagerFactory.getInstance(
            TrustManagerFactory.getDefaultAlgorithm(),
        ).apply {
            init(trustStore)
        }

        return SSLContext.getInstance("TLS").apply {
            init(null, trustManagerFactory.trustManagers, null)
        }
    }

    private fun resourcePath(name: String): Path =
        Path.of(requireNotNull(javaClass.getResource(name)).toURI())

    private data class RunningServer(
        val server: TcpServer,
        val port: Int,
    )

    private abstract class ProtocolTestClient(
        protected val socket: Socket,
    ) : AutoCloseable {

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
            writer.write(
                ProtocolCodec.encode(
                    ProtocolMessage(
                        type = type,
                        requestId = requestId,
                        sessionToken = sessionToken,
                        payload = payload,
                    ),
                ),
            )
            writer.write("\n")
            writer.flush()
        }

        fun sendLogin(
            username: String = "demo",
            password: String = "demo",
            requestId: String = "login",
        ) {
            send(
                type = MessageType.AUTH_LOGIN,
                requestId = requestId,
                payload = ProtocolCodec.encodePayload(Credentials(username, password)),
            )
        }

        fun login(): AuthResult {
            sendLogin()

            val message = read()
            assertEquals(MessageType.AUTH_OK, message.type)
            assertNull(message.sessionToken)

            return ProtocolCodec.decodePayload<AuthResult>(message)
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

        override fun close() {
            runCatching { socket.close() }
        }
    }

    private class TlsTestClient(
        port: Int,
        context: SSLContext,
    ) : ProtocolTestClient(
        (context.socketFactory.createSocket("127.0.0.1", port) as SSLSocket).apply {
            soTimeout = 5_000
            startHandshake()
        },
    )

    private class PlainTestClient(
        port: Int,
    ) : ProtocolTestClient(
        Socket("127.0.0.1", port).apply { soTimeout = 5_000 },
    )

    companion object {
        private val PASSWORD = "changeit".toCharArray()
    }
}
