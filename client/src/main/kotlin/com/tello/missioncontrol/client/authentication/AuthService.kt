package com.tello.missioncontrol.client.authentication

import com.tello.missioncontrol.client.ClientConfig
import com.tello.missioncontrol.client.ClientException
import com.tello.missioncontrol.client.tcp.ControlChannel
import com.tello.missioncontrol.shared.models.AuthResult
import com.tello.missioncontrol.shared.models.Credentials
import com.tello.missioncontrol.shared.protocol.MessageType
import com.tello.missioncontrol.shared.protocol.ProtocolCodec

/** Envia `AUTH_LOGIN` y valida la respuesta `AUTH_OK`. */
class AuthService(
    private val channel: ControlChannel,
    private val config: ClientConfig,
) {

    suspend fun login(username: String, password: String): AuthResult {
        val response = channel.request(
            type = MessageType.AUTH_LOGIN,
            payload = ProtocolCodec.encodePayload(Credentials(username, password)),
            sessionToken = null,
            timeoutMs = config.requestTimeoutMs,
        )

        if (response.type != MessageType.AUTH_OK) {
            throw ClientException("Respuesta inesperada al login: ${response.type}.")
        }

        return ProtocolCodec.decodePayload<AuthResult>(response)
    }
}
