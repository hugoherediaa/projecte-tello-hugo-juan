package com.tello.missioncontrol.server.tcp

import com.tello.missioncontrol.shared.models.AuthResult
import com.tello.missioncontrol.shared.models.Credentials
import com.tello.missioncontrol.shared.models.ServerError
import com.tello.missioncontrol.shared.protocol.ErrorPayload
import com.tello.missioncontrol.shared.protocol.MessageType
import com.tello.missioncontrol.shared.protocol.ProtocolCodec
import com.tello.missioncontrol.shared.protocol.ProtocolMessage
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

/** Recursos y contexto TLS compartidos por los tests de integracion. */
internal object TlsTestSupport {

    val password: CharArray = "changeit".toCharArray()

    fun resourcePath(name: String): Path =
        Path.of(requireNotNull(TlsTestSupport::class.java.getResource(name)).toURI())

    fun clientContext(): SSLContext {
        val trustStore = KeyStore.getInstance("PKCS12").apply {
            Files.newInputStream(resourcePath("/tls/test-truststore.p12")).use { stream ->
                load(stream, password)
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
}

/** Cliente de protocolo sobre un socket ya conectado (TLS o plano). */
internal abstract class ProtocolTestClient(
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
        username: String,
        password: String,
        requestId: String = "login",
    ) {
        send(
            type = MessageType.AUTH_LOGIN,
            requestId = requestId,
            payload = ProtocolCodec.encodePayload(Credentials(username, password)),
        )
    }

    fun login(
        username: String,
        password: String,
        requestId: String = "login",
    ): AuthResult {
        sendLogin(username, password, requestId)

        val message = read()
        check(message.type == MessageType.AUTH_OK) {
            "Se esperaba AUTH_OK y llego ${message.type}"
        }

        return ProtocolCodec.decodePayload<AuthResult>(message)
    }

    fun read(): ProtocolMessage {
        val line = reader.readLine() ?: error("El servidor cerro la conexion")
        return ProtocolCodec.decode(line)
    }

    /** Lee mensajes hasta encontrar uno del [type] y, opcionalmente, [requestId]. */
    fun await(type: MessageType, requestId: String? = null): ProtocolMessage {
        while (true) {
            val message = read()
            if (message.type == type && (requestId == null || message.requestId == requestId)) {
                return message
            }
        }
    }

    fun readError(): ServerError {
        val message = read()
        check(message.type == MessageType.ERROR) {
            "Se esperaba ERROR y llego ${message.type}"
        }
        return ProtocolCodec.decodePayload<ErrorPayload>(message).error
    }

    fun expectClosed() {
        try {
            val line = reader.readLine()
            check(line == null) { "Se esperaba que el servidor cerrara la conexion" }
        } catch (exception: java.io.IOException) {
            // La conexion se ha cerrado de forma abrupta; tambien es valido.
        }
    }

    override fun close() {
        runCatching { socket.close() }
    }
}

/** Cliente TLS contra `127.0.0.1:[port]` con el truststore de test. */
internal class TlsProtocolClient(
    port: Int,
    context: SSLContext = TlsTestSupport.clientContext(),
) : ProtocolTestClient(
    (context.socketFactory.createSocket("127.0.0.1", port) as SSLSocket).apply {
        soTimeout = 10_000
        startHandshake()
    },
)

/** Cliente TCP plano contra `127.0.0.1:[port]`. */
internal class PlainProtocolClient(
    port: Int,
) : ProtocolTestClient(
    Socket("127.0.0.1", port).apply { soTimeout = 10_000 },
)
