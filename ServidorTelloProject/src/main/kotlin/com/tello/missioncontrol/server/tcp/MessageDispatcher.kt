package com.tello.missioncontrol.server.tcp

import com.tello.missioncontrol.server.authentication.AuthOutcome
import com.tello.missioncontrol.server.authentication.AuthService
import com.tello.missioncontrol.server.security.TokenService
import com.tello.missioncontrol.server.security.TokenValidation
import com.tello.missioncontrol.shared.models.Credentials
import com.tello.missioncontrol.shared.models.ErrorCode
import com.tello.missioncontrol.shared.protocol.MessageType
import com.tello.missioncontrol.shared.protocol.ProtocolCodec
import com.tello.missioncontrol.shared.protocol.ProtocolMessage
import kotlinx.serialization.SerializationException
import org.slf4j.LoggerFactory

/**
 * Enrutado de los mensajes que llegan por TCP.
 *
 * `PING` y `AUTH_LOGIN` estan exentos de token. El resto de mensajes de
 * cliente a servidor exigen una sesion valida ligada a la conexion. La cola y
 * las ordenes de vuelo se completan en fases posteriores.
 */
class MessageDispatcher(
    private val authService: AuthService,
    private val tokenService: TokenService,
) {

    private val logger = LoggerFactory.getLogger(MessageDispatcher::class.java)

    suspend fun dispatch(session: ClientSession, message: ProtocolMessage) {
        when (message.type) {
            MessageType.PING -> session.send(
                ProtocolMessage(
                    type = MessageType.PONG,
                    requestId = message.requestId,
                ),
            )

            MessageType.AUTH_LOGIN -> handleLogin(session, message)

            MessageType.QUEUE_JOIN,
            MessageType.QUEUE_LEAVE,
            MessageType.QUEUE_STATUS,
            MessageType.TURN_RELEASE,
            MessageType.FLIGHT_ORDER,
            -> handleProtected(session, message)

            else -> session.sendError(
                code = ErrorCode.UNSUPPORTED_TYPE,
                message = "El tipo ${message.type} no es valido en esta direccion.",
                requestId = message.requestId,
            )
        }
    }

    private suspend fun handleLogin(session: ClientSession, message: ProtocolMessage) {
        if (!session.secureChannel) {
            session.sendError(
                code = ErrorCode.INVALID_COMMAND,
                message = "El login solo esta disponible sobre una conexion segura.",
                requestId = message.requestId,
            )
            return
        }

        if (session.isAuthenticated) {
            session.sendError(
                code = ErrorCode.INVALID_COMMAND,
                message = "La sesion ya esta autenticada.",
                requestId = message.requestId,
            )
            return
        }

        val credentials = try {
            ProtocolCodec.decodePayload<Credentials>(message)
        } catch (exception: SerializationException) {
            session.sendError(
                code = ErrorCode.MALFORMED_MESSAGE,
                message = "El payload de AUTH_LOGIN no es valido.",
                requestId = message.requestId,
            )
            return
        }

        when (
            val outcome = authService.authenticate(
                username = credentials.username,
                password = credentials.password,
                connectionId = session.id,
            )
        ) {
            is AuthOutcome.Success -> {
                session.markAuthenticated(outcome.result.username)

                outcome.replacedConnectionId?.let { previous ->
                    logger.info(
                        "El usuario {} inicia sesion en {}; se cierra la conexion {}",
                        outcome.result.username,
                        session.shortId,
                        previous.take(8),
                    )
                    session.closeConnection(previous)
                }

                session.send(
                    ProtocolMessage(
                        type = MessageType.AUTH_OK,
                        requestId = message.requestId,
                        sessionToken = null,
                        payload = ProtocolCodec.encodePayload(outcome.result),
                    ),
                )
            }

            AuthOutcome.InvalidCredentials -> {
                val failures = session.recordLoginFailure()
                logger.warn(
                    "Login fallido en la conexion {} (intento {})",
                    session.shortId,
                    failures,
                )

                session.sendError(
                    code = ErrorCode.INVALID_CREDENTIALS,
                    message = "Usuario o contrasena incorrectos.",
                    requestId = message.requestId,
                )

                if (session.isLoginBlocked) {
                    logger.warn(
                        "Conexion {} cerrada tras {} intentos de login fallidos",
                        session.shortId,
                        failures,
                    )
                    session.requestClose()
                }
            }
        }
    }

    private suspend fun handleProtected(session: ClientSession, message: ProtocolMessage) {
        when (tokenService.validate(message.sessionToken, session.id)) {
            is TokenValidation.Valid -> session.sendError(
                code = ErrorCode.NOT_IMPLEMENTED,
                message = "El mensaje ${message.type} todavia no esta implementado.",
                requestId = message.requestId,
            )

            TokenValidation.Missing,
            TokenValidation.Unknown,
            TokenValidation.WrongConnection,
            -> session.sendError(
                code = ErrorCode.UNAUTHENTICATED,
                message = "El mensaje ${message.type} requiere una sesion valida.",
                requestId = message.requestId,
            )

            TokenValidation.Expired -> session.sendError(
                code = ErrorCode.TOKEN_EXPIRED,
                message = "El token de sesion ha caducado.",
                requestId = message.requestId,
            )
        }
    }
}
