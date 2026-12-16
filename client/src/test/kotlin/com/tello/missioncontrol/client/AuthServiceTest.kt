package com.tello.missioncontrol.client

import com.tello.missioncontrol.client.authentication.AuthService
import com.tello.missioncontrol.client.tcp.ControlChannel
import com.tello.missioncontrol.shared.models.AuthResult
import com.tello.missioncontrol.shared.models.Credentials
import com.tello.missioncontrol.shared.models.ErrorCode
import com.tello.missioncontrol.shared.models.ServerError
import com.tello.missioncontrol.shared.models.SessionToken
import com.tello.missioncontrol.shared.protocol.ErrorPayload
import com.tello.missioncontrol.shared.protocol.MessageType
import com.tello.missioncontrol.shared.protocol.ProtocolCodec
import com.tello.missioncontrol.shared.protocol.ProtocolMessage
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class AuthServiceTest {

    @Test
    fun `login correcto devuelve el token de sesion`() = runBlocking {
        val token = SessionToken("token-1", "juan", 1L, 2L)
        val server = ScriptedServer { message ->
            ProtocolMessage(
                type = MessageType.AUTH_OK,
                requestId = message.requestId,
                payload = ProtocolCodec.encodePayload(AuthResult("juan", token)),
            )
        }.start()

        val config = config(server.port)
        val channel = ControlChannel(config)

        try {
            channel.connect()
            val result = AuthService(channel, config).login("juan", "secreto")

            assertEquals(token, result.sessionToken)

            val sent = server.received.single()
            assertEquals(MessageType.AUTH_LOGIN, sent.type)
            assertNull(sent.sessionToken)
            assertEquals("juan", ProtocolCodec.decodePayload<Credentials>(sent).username)
        } finally {
            channel.close()
            server.close()
        }
    }

    @Test
    fun `credenciales invalidas lanzan server error`() = runBlocking {
        val server = ScriptedServer { message ->
            ProtocolMessage(
                type = MessageType.ERROR,
                requestId = message.requestId,
                payload = ProtocolCodec.encodePayload(
                    ErrorPayload(
                        ServerError(ErrorCode.INVALID_CREDENTIALS, "Usuario o contrasena incorrectos."),
                    ),
                ),
            )
        }.start()

        val config = config(server.port)
        val channel = ControlChannel(config)

        try {
            channel.connect()
            val exception = assertFailsWith<ServerErrorException> {
                AuthService(channel, config).login("juan", "mal")
            }

            assertEquals(ErrorCode.INVALID_CREDENTIALS, exception.error.code)
        } finally {
            channel.close()
            server.close()
        }
    }

    private fun config(port: Int): ClientConfig = ClientConfig(
        serverHost = "127.0.0.1",
        serverPort = port,
        tlsEnabled = false,
        requestTimeoutMs = 2_000,
        flightTimeoutMs = 4_000,
        heartbeatIntervalSeconds = 30,
    )
}
