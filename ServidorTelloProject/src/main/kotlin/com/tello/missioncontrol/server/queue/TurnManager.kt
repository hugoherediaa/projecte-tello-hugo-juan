package com.tello.missioncontrol.server.queue

import com.tello.missioncontrol.server.history.NoOpTurnHistoryRecorder
import com.tello.missioncontrol.server.history.TurnHistoryRecorder
import com.tello.missioncontrol.server.security.TurnTokenService
import com.tello.missioncontrol.server.security.TurnTokenValidation
import com.tello.missioncontrol.shared.models.ParticipantState
import com.tello.missioncontrol.shared.models.SessionState
import com.tello.missioncontrol.shared.models.TurnToken
import com.tello.missioncontrol.shared.protocol.MessageType
import com.tello.missioncontrol.shared.protocol.ProtocolCodec
import com.tello.missioncontrol.shared.protocol.ProtocolMessage
import com.tello.missioncontrol.shared.protocol.QueueUpdatePayload
import com.tello.missioncontrol.shared.protocol.TurnEndReason
import com.tello.missioncontrol.shared.protocol.TurnEndedPayload
import com.tello.missioncontrol.shared.protocol.TurnGrantedPayload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.slf4j.LoggerFactory
import java.time.Clock
import kotlin.math.ceil

/** Resultado de un `QUEUE_JOIN`. */
sealed interface QueueJoinOutcome {

    data class Joined(val state: SessionState) : QueueJoinOutcome

    data class AlreadyJoined(val state: SessionState) : QueueJoinOutcome

    data object AlreadyPiloting : QueueJoinOutcome
}

/** Resultado de un `QUEUE_LEAVE`. */
sealed interface QueueLeaveOutcome {

    data class Left(val state: SessionState) : QueueLeaveOutcome

    data object NotQueued : QueueLeaveOutcome

    data object Piloting : QueueLeaveOutcome
}

/** Resultado de un `TURN_RELEASE`. */
sealed interface TurnReleaseOutcome {

    data class Released(val state: SessionState) : TurnReleaseOutcome

    /** Token ausente o desconocido: el cliente debe volver a pedir turno. */
    data object InvalidToken : TurnReleaseOutcome

    /** El token existe pero ha caducado. */
    data object TokenExpired : TurnReleaseOutcome

    /** El token pertenece a otro usuario u otra conexion. */
    data object NotYourTurn : TurnReleaseOutcome
}

/**
 * Gestor de turnos: exclusión mutua, temporizador y difusión del estado.
 *
 * La cola no conoce conexiones; este gestor resuelve el `connectionId` del
 * siguiente piloto a traves de [TurnNotifier] al conceder el turno. El estado
 * se protege con [mutex] y las transiciones completas se serializan con
 * [transitionMutex]; los envios se hacen fuera de [mutex] para que un cliente
 * lento no bloquee el estado.
 */
class TurnManager(
    private val queue: TurnQueue,
    private val turnTokens: TurnTokenService,
    private val notifier: TurnNotifier,
    private val clock: Clock = Clock.systemUTC(),
    private val history: TurnHistoryRecorder = NoOpTurnHistoryRecorder,
) {

    private val logger = LoggerFactory.getLogger(TurnManager::class.java)

    /** Protege [activePilot]. */
    private val mutex = Mutex()

    /** Serializa transiciones completas (join, leave, release, expiracion...). */
    private val transitionMutex = Mutex()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var activePilot: ActivePilot? = null

    /** Estado actual de [username]. */
    suspend fun status(username: String): SessionState =
        stateOf(username, clock.millis())

    /** Token del piloto activo, o null si no hay ninguno. */
    suspend fun activeTurnToken(): TurnToken? = mutex.withLock {
        activePilot?.token
    }

    /**
     * Fotografia del estado de la cola para la API.
     *
     * No toma [transitionMutex]: un cliente TCP lento puede retenerlo durante
     * `notifier.send` y bloquearia la consulta. La foto es coherente por
     * componente (piloto y cola se leen con sus propios mutex), pero no es un
     * instante globalmente serializado con las transiciones.
     *
     * No expone el token ni el `connectionId` del piloto.
     */
    suspend fun snapshot(): QueueStateSnapshot {
        val active = mutex.withLock { activePilot }
        val nowMs = clock.millis()
        val queueSnapshot = queue.snapshot(active?.username, nowMs)

        return QueueStateSnapshot(
            entries = queueSnapshot.entries,
            activePilotUsername = active?.username,
            activeTurnEndsAtEpochMs = active?.endsAtEpochMs,
            activeSecondsRemaining = active?.let {
                remainingSeconds(it.endsAtEpochMs, nowMs)
            },
            updatedAtEpochMs = nowMs,
        )
    }

    /** Añade a [username] a la cola y concede el turno si no hay piloto. */
    suspend fun join(username: String, connectionId: String): QueueJoinOutcome =
        transitionMutex.withLock {
            val now = clock.millis()
            val isPiloting = mutex.withLock { activePilot?.username == username }
            if (isPiloting) {
                return@withLock QueueJoinOutcome.AlreadyPiloting
            }

            return@withLock when (val joined = queue.join(username, now)) {
                is JoinResult.AlreadyJoined -> QueueJoinOutcome.AlreadyJoined(
                    stateOf(username, now),
                )

                is JoinResult.Joined -> {
                    promoteNext()
                    broadcastQueueUpdate()
                    QueueJoinOutcome.Joined(stateOf(username, clock.millis()))
                }
            }
        }

    /** Saca a [username] de la cola. */
    suspend fun leave(username: String): QueueLeaveOutcome =
        transitionMutex.withLock {
            val isPiloting = mutex.withLock { activePilot?.username == username }
            if (isPiloting) {
                return@withLock QueueLeaveOutcome.Piloting
            }

            if (!queue.remove(username)) {
                return@withLock QueueLeaveOutcome.NotQueued
            }

            broadcastQueueUpdate()
            QueueLeaveOutcome.Left(stateOf(username, clock.millis()))
        }

    /**
     * Libera el turno de [username].
     *
     * No genera `TURN_ENDED`: el cliente que libera recibe `QUEUE_UPDATE` con
     * estado `OBSERVING` y el siguiente recibe `TURN_GRANTED`.
     */
    suspend fun release(
        username: String,
        connectionId: String,
        tokenValue: String?,
    ): TurnReleaseOutcome = transitionMutex.withLock {
        when (val validation = turnTokens.validate(tokenValue, username, connectionId)) {
            is TurnTokenValidation.Valid -> Unit
            TurnTokenValidation.Missing,
            TurnTokenValidation.Unknown,
            -> return@withLock TurnReleaseOutcome.InvalidToken

            TurnTokenValidation.Expired -> return@withLock TurnReleaseOutcome.TokenExpired
            TurnTokenValidation.WrongUser,
            TurnTokenValidation.WrongConnection,
            -> return@withLock TurnReleaseOutcome.NotYourTurn
        }

        val value = requireNotNull(tokenValue)
        val released = mutex.withLock {
            val active = activePilot
            if (active == null || active.token.value != value) {
                null
            } else {
                activePilot = null
                active
            }
        } ?: return@withLock TurnReleaseOutcome.NotYourTurn

        released.timerJob?.cancel()
        turnTokens.revoke(value)
        val nextPilot = promoteNext()
        recordTurnEnd(released.turnId, TurnEndReason.RELEASED, nextPilot)
        broadcastQueueUpdate()

        TurnReleaseOutcome.Released(stateOf(username, clock.millis()))
    }

    /**
     * Valida el token de una `FLIGHT_ORDER` contra el piloto activo.
     *
     * Si el token es valido pero ya no corresponde al piloto activo (carrera
     * con la expiracion), se trata como desconocido.
     */
    suspend fun validateFlightOrder(
        username: String,
        connectionId: String,
        tokenValue: String?,
    ): TurnTokenValidation {
        val validation = turnTokens.validate(tokenValue, username, connectionId)
        if (validation !is TurnTokenValidation.Valid) {
            return validation
        }

        val matches = mutex.withLock {
            activePilot?.token?.value == validation.token.value
        }
        return if (matches) validation else TurnTokenValidation.Unknown
    }

    /**
     * Gestiona la desconexion de un usuario.
     *
     * Si era el piloto, el turno pasa al siguiente y se intenta enviar
     * `TURN_ENDED(DISCONNECTED)`. Si estaba en espera, se elimina de la cola.
     */
    suspend fun onDisconnected(username: String, connectionId: String) {
        transitionMutex.withLock {
            val removedFromQueue = queue.remove(username)
            val pilot = mutex.withLock {
                val active = activePilot
                if (
                    active != null &&
                    active.username == username &&
                    active.connectionId == connectionId
                ) {
                    activePilot = null
                    active
                } else {
                    null
                }
            }

            if (pilot == null && !removedFromQueue) {
                return@withLock
            }

            if (pilot != null) {
                pilot.timerJob?.cancel()
                turnTokens.revoke(pilot.token.value)
            }

            val nextPilot = if (pilot != null) promoteNext() else null
            if (pilot != null) {
                recordTurnEnd(pilot.turnId, TurnEndReason.DISCONNECTED, nextPilot)
                notifyTurnEnded(username, TurnEndReason.DISCONNECTED, nextPilot)
            }
            broadcastQueueUpdate()
        }
    }

    /** Cancela los temporizadores pendientes y descarta el estado en vuelo. */
    fun close() {
        scope.cancel()
    }

    /**
     * Concede el turno al primero de la cola si no hay piloto.
     *
     * Si el envio de `TURN_GRANTED` falla, el candidato se descarta y se prueba
     * con el siguiente. Debe llamarse con [transitionMutex] tomado.
     */
    private suspend fun promoteNext(): String? {
        while (true) {
            mutex.withLock { activePilot }?.let { return it.username }

            val next = queue.poll() ?: return null
            val connectionId = notifier.connectionIdOf(next)
            if (connectionId == null) {
                logger.debug("Se descarta a {} de la cola: ya no esta conectado", next)
                continue
            }

            val token = turnTokens.issue(next, connectionId)
            val timerJob = scope.launch(start = CoroutineStart.LAZY) {
                delay((token.expiresAtEpochMs - clock.millis()).coerceAtLeast(0L))
                expireIfActive(token.value)
            }

            mutex.withLock {
                activePilot = ActivePilot(
                    username = next,
                    connectionId = connectionId,
                    token = token,
                    endsAtEpochMs = token.expiresAtEpochMs,
                    timerJob = timerJob,
                    turnId = null,
                )
            }

            val granted = runCatching {
                notifier.send(next, turnGrantedMessage(token))
            }.getOrElse { false }

            if (granted) {
                timerJob.start()
                val turnId = runCatching {
                    history.start(next, token.issuedAtEpochMs, token.expiresAtEpochMs)
                }.getOrElse { exception ->
                    logger.warn("No se pudo registrar el inicio del turno de {}", next, exception)
                    null
                }
                mutex.withLock {
                    val active = activePilot
                    if (active?.token?.value == token.value) {
                        activePilot = active.copy(turnId = turnId)
                    }
                }
                return next
            }

            logger.debug("No se pudo conceder el turno a {}; se descarta", next)
            mutex.withLock {
                if (activePilot?.token?.value == token.value) {
                    activePilot = null
                }
            }
            timerJob.cancel()
            turnTokens.revoke(token.value)
        }
    }

    /** Cierra el turno si el token sigue siendo el del piloto activo. */
    private suspend fun expireIfActive(tokenValue: String) {
        transitionMutex.withLock {
            val expired = mutex.withLock {
                val active = activePilot
                if (active != null && active.token.value == tokenValue) {
                    activePilot = null
                    active
                } else {
                    null
                }
            } ?: return@withLock

            turnTokens.revoke(tokenValue)
            val nextPilot = promoteNext()
            recordTurnEnd(expired.turnId, TurnEndReason.EXPIRED, nextPilot)
            notifyTurnEnded(expired.username, TurnEndReason.EXPIRED, nextPilot)
            broadcastQueueUpdate()
        }
    }

    private suspend fun broadcastQueueUpdate() {
        for (username in notifier.onlineUsernames()) {
            val message = ProtocolMessage(
                type = MessageType.QUEUE_UPDATE,
                requestId = null,
                payload = ProtocolCodec.encodePayload(
                    QueueUpdatePayload(stateOf(username, clock.millis())),
                ),
            )

            val sent = runCatching {
                notifier.send(username, message)
            }.getOrElse { false }
            if (!sent) {
                logger.debug("No se pudo enviar QUEUE_UPDATE a {}", username)
            }
        }
    }

    private fun turnGrantedMessage(token: TurnToken): ProtocolMessage =
        ProtocolMessage(
            type = MessageType.TURN_GRANTED,
            requestId = null,
            payload = ProtocolCodec.encodePayload(TurnGrantedPayload(token)),
        )

    private suspend fun notifyTurnEnded(
        username: String,
        reason: TurnEndReason,
        nextPilotUsername: String?,
    ) {
        val message = ProtocolMessage(
            type = MessageType.TURN_ENDED,
            requestId = null,
            payload = ProtocolCodec.encodePayload(
                TurnEndedPayload(reason = reason, nextPilotUsername = nextPilotUsername),
            ),
        )

        val sent = runCatching {
            notifier.send(username, message)
        }.getOrElse { false }
        if (!sent) {
            logger.debug("No se pudo enviar TURN_ENDED a {}", username)
        }
    }

    /**
     * Registra el fin de un turno sin romper la transicion si el historial falla.
     *
     * Se llama despues de promover al siguiente piloto para poder guardar su
     * username; el estado activo del turno anterior (temporizador y token) ya se
     * ha cerrado antes de promover.
     */
    private suspend fun recordTurnEnd(
        turnId: String?,
        reason: TurnEndReason,
        nextPilotUsername: String?,
    ) {
        if (turnId == null) {
            return
        }

        runCatching {
            history.end(
                turnId = turnId,
                endedAtEpochMs = clock.millis(),
                endReason = reason,
                nextPilotUsername = nextPilotUsername,
            )
        }.onFailure { exception ->
            logger.warn("No se pudo registrar el fin del turno {}", turnId, exception)
        }
    }

    private suspend fun stateOf(username: String, nowMs: Long): SessionState {
        val active = mutex.withLock { activePilot }

        if (active?.username == username) {
            return SessionState(
                username = username,
                state = ParticipantState.PILOTING,
                sessionSecondsRemaining = remainingSeconds(active.endsAtEpochMs, nowMs),
            )
        }

        val position = queue.positionOf(username)
            ?: return SessionState(
                username = username,
                state = ParticipantState.OBSERVING,
            )

        // La posicion publica cuenta al piloto activo: si hay piloto, el
        // primero en espera ocupa la posicion 2. La estimacion, en cambio, se
        // calcula sobre la posicion real entre los que esperan.
        val displayPosition = if (active != null) position + 1 else position

        return SessionState(
            username = username,
            state = ParticipantState.WAITING,
            queuePosition = displayPosition,
            estimatedWaitSeconds = estimateWaitSeconds(
                position = position,
                activePilotEndsAtEpochMs = active?.endsAtEpochMs,
                nowMs = nowMs,
                turnDurationMillis = turnTokens.durationMillis,
            ),
        )
    }

    private data class ActivePilot(
        val username: String,
        val connectionId: String,
        val token: TurnToken,
        val endsAtEpochMs: Long,
        val timerJob: Job?,
        val turnId: String?,
    )

    companion object {

        /**
         * Formula de espera estimada:
         * - con piloto: `ceil(restante) + (posicion - 1) * duracion`
         * - sin piloto: `(posicion - 1) * duracion`
         */
        internal fun estimateWaitSeconds(
            position: Int,
            activePilotEndsAtEpochMs: Long?,
            nowMs: Long,
            turnDurationMillis: Long,
        ): Int {
            val turnSeconds = ceilSeconds(turnDurationMillis)
            val remaining = activePilotEndsAtEpochMs
                ?.let { ceilSeconds(it - nowMs) }
                ?: 0
            return remaining + (position - 1) * turnSeconds
        }

        private fun remainingSeconds(endsAtEpochMs: Long, nowMs: Long): Int =
            ceilSeconds(endsAtEpochMs - nowMs)

        private fun ceilSeconds(millis: Long): Int =
            ceil(millis.coerceAtLeast(0L) / 1000.0).toInt()
    }
}
