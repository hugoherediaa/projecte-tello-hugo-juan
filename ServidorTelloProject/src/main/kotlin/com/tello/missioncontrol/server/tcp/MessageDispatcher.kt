package com.tello.missioncontrol.server.tcp

import com.tello.missioncontrol.server.authentication.AuthOutcome
import com.tello.missioncontrol.server.authentication.AuthService
import com.tello.missioncontrol.server.queue.QueueJoinOutcome
import com.tello.missioncontrol.server.queue.QueueLeaveOutcome
import com.tello.missioncontrol.server.queue.TurnManager
import com.tello.missioncontrol.server.queue.TurnReleaseOutcome
import com.tello.missioncontrol.server.security.TokenService
import com.tello.missioncontrol.server.security.TokenValidation
import com.tello.missioncontrol.server.security.TurnTokenValidation
import com.tello.missioncontrol.server.udp.DroneController
import com.tello.missioncontrol.shared.models.Credentials
import com.tello.missioncontrol.shared.models.ErrorCode
import com.tello.missioncontrol.shared.models.FlightOrder
import com.tello.missioncontrol.shared.models.FlightResult
import com.tello.missioncontrol.shared.models.ServerError
import com.tello.missioncontrol.shared.models.SessionState
import com.tello.missioncontrol.shared.protocol.MessageType
import com.tello.missioncontrol.shared.protocol.ProtocolCodec
import com.tello.missioncontrol.shared.protocol.ProtocolMessage
import com.tello.missioncontrol.shared.protocol.QueueUpdatePayload
import com.tello.missioncontrol.shared.protocol.TurnReleasePayload
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import org.slf4j.LoggerFactory

/**
 * Enrutado de los mensajes que llegan por TCP.
 *
 * `PING` y `AUTH_LOGIN` estan exentos de token. El resto de mensajes de
 * cliente a servidor exigen una sesion valida ligada a la conexion; la cola y
 * el turno se delegan en [TurnManager].
 */
class MessageDispatcher(
    private val authService: AuthService,
    private val tokenService: TokenService,
    private val turnManager: TurnManager,
    /**
     * Devuelve el dron activo, o null si no hay ninguno disponible.
     *
     * Es una funcion y no una referencia fija porque el dron arranca despues de
     * construir el despachador.
     */
    private val droneProvider: () -> DroneController? = { null },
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
        val username = when (
            val validation = tokenService.validate(message.sessionToken, session.id)
        ) {
            is TokenValidation.Valid -> validation.token.username

            TokenValidation.Missing,
            TokenValidation.Unknown,
            TokenValidation.WrongConnection,
            -> {
                session.sendError(
                    code = ErrorCode.UNAUTHENTICATED,
                    message = "El mensaje ${message.type} requiere una sesion valida.",
                    requestId = message.requestId,
                )
                return
            }

            TokenValidation.Expired -> {
                session.sendError(
                    code = ErrorCode.TOKEN_EXPIRED,
                    message = "El token de sesion ha caducado.",
                    requestId = message.requestId,
                )
                return
            }
        }

        when (message.type) {
            MessageType.QUEUE_JOIN -> handleQueueJoin(session, message, username)
            MessageType.QUEUE_LEAVE -> handleQueueLeave(session, message, username)
            MessageType.QUEUE_STATUS -> handleQueueStatus(session, message, username)
            MessageType.TURN_RELEASE -> handleTurnRelease(session, message, username)
            MessageType.FLIGHT_ORDER -> handleFlightOrder(session, message, username)
            else -> session.sendError(
                code = ErrorCode.UNSUPPORTED_TYPE,
                message = "El tipo ${message.type} no es valido en esta direccion.",
                requestId = message.requestId,
            )
        }
    }

    private suspend fun handleQueueJoin(
        session: ClientSession,
        message: ProtocolMessage,
        username: String,
    ) {
        when (val outcome = turnManager.join(username, session.id)) {
            is QueueJoinOutcome.Joined -> sendQueueUpdate(
                session = session,
                requestId = message.requestId,
                state = outcome.state,
            )

            is QueueJoinOutcome.AlreadyJoined -> session.sendError(
                code = ErrorCode.QUEUE_ALREADY_JOINED,
                message = "El usuario ya esta en la cola.",
                requestId = message.requestId,
            )

            QueueJoinOutcome.AlreadyPiloting -> session.sendError(
                code = ErrorCode.INVALID_COMMAND,
                message = "El usuario ya tiene el turno.",
                requestId = message.requestId,
            )
        }
    }

    private suspend fun handleQueueLeave(
        session: ClientSession,
        message: ProtocolMessage,
        username: String,
    ) {
        when (val outcome = turnManager.leave(username)) {
            is QueueLeaveOutcome.Left -> sendQueueUpdate(
                session = session,
                requestId = message.requestId,
                state = outcome.state,
            )

            QueueLeaveOutcome.NotQueued -> session.sendError(
                code = ErrorCode.QUEUE_EMPTY,
                message = "El usuario no esta en la cola.",
                requestId = message.requestId,
            )

            QueueLeaveOutcome.Piloting -> session.sendError(
                code = ErrorCode.INVALID_COMMAND,
                message = "No se puede abandonar la cola mientras se pilota.",
                requestId = message.requestId,
            )
        }
    }

    private suspend fun handleQueueStatus(
        session: ClientSession,
        message: ProtocolMessage,
        username: String,
    ) {
        sendQueueUpdate(
            session = session,
            requestId = message.requestId,
            state = turnManager.status(username),
        )
    }

    private suspend fun handleTurnRelease(
        session: ClientSession,
        message: ProtocolMessage,
        username: String,
    ) {
        val payload = try {
            ProtocolCodec.decodePayload<TurnReleasePayload>(message)
        } catch (exception: SerializationException) {
            session.sendError(
                code = ErrorCode.MALFORMED_MESSAGE,
                message = "El payload de TURN_RELEASE no es valido.",
                requestId = message.requestId,
            )
            return
        }

        when (
            val outcome = turnManager.release(
                username = username,
                connectionId = session.id,
                tokenValue = payload.turnToken,
            )
        ) {
            is TurnReleaseOutcome.Released -> sendQueueUpdate(
                session = session,
                requestId = message.requestId,
                state = outcome.state,
            )

            TurnReleaseOutcome.InvalidToken -> session.sendError(
                code = ErrorCode.INVALID_TOKEN,
                message = "El token de turno no es valido.",
                requestId = message.requestId,
            )

            TurnReleaseOutcome.TokenExpired -> session.sendError(
                code = ErrorCode.TOKEN_EXPIRED,
                message = "El token de turno ha caducado.",
                requestId = message.requestId,
            )

            TurnReleaseOutcome.NotYourTurn -> session.sendError(
                code = ErrorCode.NOT_YOUR_TURN,
                message = "El token de turno no pertenece a esta sesion.",
                requestId = message.requestId,
            )
        }
    }

    private suspend fun handleFlightOrder(
        session: ClientSession,
        message: ProtocolMessage,
        username: String,
    ) {
        val order = try {
            ProtocolCodec.decodePayload<FlightOrder>(message)
        } catch (exception: SerializationException) {
            session.sendError(
                code = ErrorCode.MALFORMED_MESSAGE,
                message = "El payload de FLIGHT_ORDER no es valido.",
                requestId = message.requestId,
            )
            return
        }

        when (
            val validation = turnManager.validateFlightOrder(
                username = username,
                connectionId = session.id,
                tokenValue = order.turnToken,
            )
        ) {
            is TurnTokenValidation.Valid -> executeOrder(session, message, order)

            TurnTokenValidation.Missing,
            TurnTokenValidation.Unknown,
            -> session.sendError(
                code = ErrorCode.INVALID_TOKEN,
                message = "El token de turno no es valido.",
                requestId = message.requestId,
            )

            TurnTokenValidation.Expired -> session.sendError(
                code = ErrorCode.TOKEN_EXPIRED,
                message = "El token de turno ha caducado.",
                requestId = message.requestId,
            )

            TurnTokenValidation.WrongUser,
            TurnTokenValidation.WrongConnection,
            -> session.sendError(
                code = ErrorCode.NOT_YOUR_TURN,
                message = "El token de turno no pertenece a esta sesion.",
                requestId = message.requestId,
            )
        }
    }

    /**
     * Ejecuta la orden en el dron activo y responde siempre con
     * `FLIGHT_RESULT`.
     *
     * Un fallo del dron no se convierte en `ERROR`: viaja como resultado
     * rechazado para que el cliente distinga entre una orden mal formada y un
     * problema de vuelo. Sin dron disponible se rechaza con
     * `DRONE_UNAVAILABLE`.
     */
    private suspend fun executeOrder(
        session: ClientSession,
        message: ProtocolMessage,
        order: FlightOrder,
    ) {
        val drone = droneProvider()
        val result = if (drone == null) {
            rejectedOrder(
                order = order,
                code = ErrorCode.DRONE_UNAVAILABLE,
                message = "No hay ningun dron disponible.",
            )
        } else {
            try {
                drone.execute(order)
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                logger.error("Fallo inesperado ejecutando {}", order.command, exception)
                rejectedOrder(
                    order = order,
                    code = ErrorCode.INTERNAL_ERROR,
                    message = "Fallo interno al ejecutar la orden.",
                )
            }
        }

        session.send(
            ProtocolMessage(
                type = MessageType.FLIGHT_RESULT,
                requestId = message.requestId,
                payload = ProtocolCodec.encodePayload(result),
            ),
        )
    }

    private fun rejectedOrder(
        order: FlightOrder,
        code: ErrorCode,
        message: String,
    ): FlightResult = FlightResult(
        accepted = false,
        command = order.command,
        droneResponse = null,
        error = ServerError(code = code, message = message),
        executedAtEpochMs = System.currentTimeMillis(),
    )

    private suspend fun sendQueueUpdate(
        session: ClientSession,
        requestId: String?,
        state: SessionState,
    ) {
        session.send(
            ProtocolMessage(
                type = MessageType.QUEUE_UPDATE,
                requestId = requestId,
                payload = ProtocolCodec.encodePayload(QueueUpdatePayload(state)),
            ),
        )
    }
}
