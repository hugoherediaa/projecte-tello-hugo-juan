package com.tello.missioncontrol.client

import com.tello.missioncontrol.client.authentication.AuthService
import com.tello.missioncontrol.client.commands.FlightService
import com.tello.missioncontrol.client.commands.QueueService
import com.tello.missioncontrol.client.controls.FlightController
import com.tello.missioncontrol.client.controls.TurnCountdown
import com.tello.missioncontrol.client.telemetry.TelemetryStore
import com.tello.missioncontrol.client.tcp.ControlChannel
import com.tello.missioncontrol.shared.models.AuthResult
import com.tello.missioncontrol.shared.models.FlightOrder
import com.tello.missioncontrol.shared.models.FlightResult
import com.tello.missioncontrol.shared.models.ParticipantState
import com.tello.missioncontrol.shared.models.SessionState
import com.tello.missioncontrol.shared.models.Telemetry
import com.tello.missioncontrol.shared.protocol.ErrorPayload
import com.tello.missioncontrol.shared.protocol.MessageType
import com.tello.missioncontrol.shared.protocol.ProtocolCodec
import com.tello.missioncontrol.shared.protocol.ProtocolMessage
import com.tello.missioncontrol.shared.protocol.QueueUpdatePayload
import com.tello.missioncontrol.shared.protocol.TelemetryPayload
import com.tello.missioncontrol.shared.protocol.TurnEndedPayload
import com.tello.missioncontrol.shared.protocol.TurnGrantedPayload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Fachada de la aplicacion cliente.
 *
 * Une el canal TCP/TLS, los servicios de autenticacion/cola/vuelo y el estado
 * observable que consume la CLI.
 */
class TelloClient(
    private val config: ClientConfig,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : AutoCloseable {

    private val logger = LoggerFactory.getLogger(TelloClient::class.java)
    private val channel = ControlChannel(config, scope)
    private val authService = AuthService(channel, config)
    private val queueService = QueueService(channel, config)
    private val flightService = FlightService(channel, config)
    private val telemetryStore = TelemetryStore()
    private val turnCountdown = TurnCountdown()

    val flightController = FlightController()

    private val _state = MutableStateFlow(ClientSnapshot())
    val state: StateFlow<ClientSnapshot> = _state.asStateFlow()
    val telemetry: StateFlow<Telemetry?> = telemetryStore.telemetry

    private val closed = AtomicBoolean(false)

    @Volatile
    private var sessionToken: String? = null

    private var eventsJob: Job? = null
    private var closeWatcher: Job? = null
    private var countdownJob: Job? = null

    val isAuthenticated: Boolean
        get() = sessionToken != null

    suspend fun connect() {
        if (closed.get()) {
            throw ClientException("El cliente ya esta cerrado.")
        }

        channel.connect()
        startEventPump()

        closeWatcher = scope.launch {
            channel.awaitClosed()
            sessionToken = null
            stopTurnCountdown()
            _state.update {
                it.copy(
                    connected = false,
                    participantState = ParticipantState.DISCONNECTED,
                    turnToken = null,
                    turnSecondsRemaining = null,
                )
            }
            eventsJob?.cancel()
        }

        _state.update { it.copy(connected = true, participantState = ParticipantState.OBSERVING) }
        logger.info("Cliente conectado")
    }

    suspend fun login(username: String, password: String): AuthResult {
        val result = authService.login(username, password)
        sessionToken = result.sessionToken.value
        _state.update {
            it.copy(
                username = result.username,
                participantState = ParticipantState.OBSERVING,
                lastError = null,
            )
        }
        return result
    }

    suspend fun joinQueue(): QueueUpdatePayload {
        val payload = queueService.join(requireSessionToken())
        applySession(payload.session)
        return payload
    }

    suspend fun leaveQueue(): QueueUpdatePayload {
        val payload = queueService.leave(requireSessionToken())
        applySession(payload.session)
        return payload
    }

    suspend fun queueStatus(): QueueUpdatePayload {
        val payload = queueService.status(requireSessionToken())
        applySession(payload.session)
        return payload
    }

    suspend fun sendOrder(order: FlightOrder): FlightResult {
        val result = flightService.sendOrder(requireSessionToken(), order)
        _state.update { it.copy(lastFlightResult = result, lastError = result.error) }
        return result
    }

    suspend fun sendOrder(commandText: String, rawValue: String? = null): FlightResult {
        val turnToken = _state.value.turnToken?.value
            ?: throw ClientException("No tienes el turno de vuelo.")

        return sendOrder(flightController.order(turnToken, commandText, rawValue))
    }

    suspend fun releaseTurn(): TurnEndedPayload? {
        val turnToken = _state.value.turnToken?.value
            ?: throw ClientException("No tienes el turno de vuelo.")

        val ended = flightService.releaseTurn(requireSessionToken(), turnToken)
        stopTurnCountdown()
        _state.update {
            it.copy(
                participantState = ParticipantState.OBSERVING,
                turnToken = null,
                turnSecondsRemaining = null,
                queuePosition = null,
                estimatedWaitSeconds = null,
                lastError = null,
            )
        }
        return ended
    }

    /**
     * Libera el turno si el usuario pilota y cierra la conexion.
     */
    suspend fun disconnect() {
        if (closed.get()) {
            return
        }

        if (_state.value.turnToken != null && sessionToken != null) {
            runCatching {
                withTimeoutOrNull(RELEASE_ON_CLOSE_TIMEOUT_MS) { releaseTurn() }
            }
        }

        close()
    }

    private fun startEventPump() {
        if (eventsJob != null) {
            return
        }

        eventsJob = scope.launch {
            try {
                channel.events.collect { message ->
                    try {
                        handleEvent(message)
                    } catch (exception: Exception) {
                        logger.warn("No se pudo procesar {}: {}", message.type, exception.message)
                    }
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                logger.warn("Fin del bucle de eventos: {}", exception.message)
            }
        }
    }

    private fun handleEvent(message: ProtocolMessage) {
        when (message.type) {
            MessageType.QUEUE_UPDATE -> {
                val payload = decode<QueueUpdatePayload>(message) ?: return
                applySession(payload.session)
            }

            MessageType.TURN_GRANTED -> {
                val payload = decode<TurnGrantedPayload>(message) ?: return
                _state.update {
                    it.copy(
                        username = payload.turnToken.username.ifBlank { it.username },
                        participantState = ParticipantState.PILOTING,
                        queuePosition = null,
                        estimatedWaitSeconds = null,
                        turnToken = payload.turnToken,
                        turnSecondsRemaining =
                            turnCountdown.remainingSeconds(payload.turnToken),
                        lastError = null,
                    )
                }
                startTurnCountdown()
            }

            MessageType.TURN_ENDED -> {
                decode<TurnEndedPayload>(message)
                stopTurnCountdown()
                _state.update {
                    it.copy(
                        participantState = ParticipantState.OBSERVING,
                        turnToken = null,
                        turnSecondsRemaining = null,
                        queuePosition = null,
                        estimatedWaitSeconds = null,
                    )
                }
            }

            MessageType.TELEMETRY -> {
                val payload = decode<TelemetryPayload>(message) ?: return
                telemetryStore.update(payload.telemetry)
                _state.update { it.copy(telemetry = payload.telemetry) }
            }

            MessageType.FLIGHT_RESULT -> {
                val payload = decode<FlightResult>(message) ?: return
                _state.update {
                    it.copy(lastFlightResult = payload, lastError = payload.error)
                }
            }

            MessageType.ERROR -> {
                val payload = decode<ErrorPayload>(message) ?: return
                _state.update { it.copy(lastError = payload.error) }
            }

            else -> Unit
        }
    }

    private fun applySession(session: SessionState) {
        if (session.state != ParticipantState.PILOTING) {
            stopTurnCountdown()
        }

        _state.update {
            it.copy(
                username = session.username.ifBlank { it.username },
                participantState = session.state,
                queuePosition = session.queuePosition,
                estimatedWaitSeconds = session.estimatedWaitSeconds,
                turnSecondsRemaining = if (session.state == ParticipantState.PILOTING) {
                    it.turnSecondsRemaining
                } else {
                    null
                },
                lastError = null,
            )
        }
    }

    /**
     * Refresca cada segundo [ClientSnapshot.turnSecondsRemaining] mientras el
     * turno siga vigente. El valor real se calcula con [TurnCountdown]; este
     * bucle solo hace que el estado observable avance.
     */
    private fun startTurnCountdown() {
        countdownJob?.cancel()
        countdownJob = scope.launch {
            while (true) {
                val token = _state.value.turnToken ?: break
                val seconds = turnCountdown.remainingSeconds(token)
                _state.update { it.copy(turnSecondsRemaining = seconds) }
                if (seconds == 0) {
                    break
                }
                delay(COUNTDOWN_TICK_MS)
            }
        }
    }

    private fun stopTurnCountdown() {
        countdownJob?.cancel()
        countdownJob = null
    }

    private inline fun <reified T> decode(message: ProtocolMessage): T? =
        runCatching { ProtocolCodec.decodePayload<T>(message) }.getOrNull()

    private fun requireSessionToken(): String =
        sessionToken ?: throw ClientException("No has iniciado sesion.")

    override fun close() {
        if (!closed.compareAndSet(false, true)) {
            return
        }

        eventsJob?.cancel()
        closeWatcher?.cancel()
        stopTurnCountdown()
        channel.close()

        sessionToken = null
        telemetryStore.clear()
        _state.update {
            it.copy(
                connected = false,
                participantState = ParticipantState.DISCONNECTED,
                turnToken = null,
                turnSecondsRemaining = null,
                queuePosition = null,
                estimatedWaitSeconds = null,
            )
        }

        scope.cancel()
    }

    private companion object {
        private const val RELEASE_ON_CLOSE_TIMEOUT_MS = 1_000L
        private const val COUNTDOWN_TICK_MS = 1_000L
    }
}
