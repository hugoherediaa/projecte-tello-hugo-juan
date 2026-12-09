package com.tello.missioncontrol.client.tcp

import com.tello.missioncontrol.client.RequestTimeoutException
import com.tello.missioncontrol.client.ServerErrorException
import com.tello.missioncontrol.shared.models.ErrorCode
import com.tello.missioncontrol.shared.models.ServerError
import com.tello.missioncontrol.shared.protocol.ErrorPayload
import com.tello.missioncontrol.shared.protocol.MessageType
import com.tello.missioncontrol.shared.protocol.ProtocolCodec
import com.tello.missioncontrol.shared.protocol.ProtocolMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Correlaciona peticiones y respuestas por `requestId`.
 *
 * El cliente genera un UUID por peticion, registra la espera y la completa
 * cuando llega la respuesta con el mismo `requestId`. `TURN_ENDED` sin
 * `requestId` tambien puede cerrar un `TURN_RELEASE` pendiente.
 */
class RequestTracker(
    private val send: suspend (ProtocolMessage) -> Unit,
) {

    private data class Pending(
        val type: MessageType,
        val deferred: CompletableDeferred<ProtocolMessage>,
    )

    private val pending = ConcurrentHashMap<String, Pending>()

    val pendingCount: Int
        get() = pending.size

    suspend fun request(
        type: MessageType,
        payload: JsonObject = JsonObject(emptyMap()),
        sessionToken: String? = null,
        timeoutMs: Long,
    ): ProtocolMessage {
        val requestId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<ProtocolMessage>()
        pending[requestId] = Pending(type, deferred)

        try {
            send(
                ProtocolMessage(
                    type = type,
                    requestId = requestId,
                    sessionToken = sessionToken,
                    payload = payload,
                ),
            )

            return try {
                withTimeout(timeoutMs) { deferred.await() }
            } catch (exception: TimeoutCancellationException) {
                throw RequestTimeoutException(type, timeoutMs)
            }
        } finally {
            pending.remove(requestId)
        }
    }

    /**
     * Intenta completar una peticion pendiente con [message].
     *
     * Devuelve `true` si el mensaje era una respuesta esperada. Los eventos
     * asincronos sin `requestId` no consumen peticiones, salvo `TURN_ENDED`,
     * que puede confirmar la liberacion del turno.
     */
    fun complete(message: ProtocolMessage): Boolean {
        val entry = message.requestId
            ?.let { requestId -> pending.remove(requestId) }
            ?: pending.entries
                .firstOrNull { (_, value) ->
                    message.type == MessageType.TURN_ENDED &&
                        value.type == MessageType.TURN_RELEASE
                }
                ?.let { (requestId, _) -> pending.remove(requestId) }

        if (entry == null) {
            return false
        }

        if (message.type == MessageType.ERROR) {
            entry.deferred.completeExceptionally(
                ServerErrorException(decodeError(message)),
            )
        } else {
            entry.deferred.complete(message)
        }
        return true
    }

    fun failAll(cause: Throwable) {
        val snapshot = pending.values.toList()
        pending.clear()
        snapshot.forEach { it.deferred.completeExceptionally(cause) }
    }

    private fun decodeError(message: ProtocolMessage): ServerError =
        runCatching { ProtocolCodec.decodePayload<ErrorPayload>(message).error }
            .getOrElse {
                ServerError(
                    code = ErrorCode.INTERNAL_ERROR,
                    message = "El servidor envio un error que no se pudo interpretar.",
                )
            }
}
