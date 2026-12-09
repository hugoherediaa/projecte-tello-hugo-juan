package com.tello.missioncontrol.client

import com.tello.missioncontrol.client.tcp.RequestTracker
import com.tello.missioncontrol.shared.models.ErrorCode
import com.tello.missioncontrol.shared.models.ServerError
import com.tello.missioncontrol.shared.protocol.ErrorPayload
import com.tello.missioncontrol.shared.protocol.MessageType
import com.tello.missioncontrol.shared.protocol.ProtocolCodec
import com.tello.missioncontrol.shared.protocol.ProtocolMessage
import com.tello.missioncontrol.shared.protocol.TurnEndReason
import com.tello.missioncontrol.shared.protocol.TurnEndedPayload
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class RequestTrackerTest {

    @Test
    fun `correlaciona la respuesta por requestId`() = runBlocking {
        var reference: RequestTracker? = null
        val tracker = RequestTracker { message ->
            reference!!.complete(
                ProtocolMessage(type = MessageType.PONG, requestId = message.requestId),
            )
        }
        reference = tracker

        val response = tracker.request(MessageType.PING, timeoutMs = 1_000)

        assertEquals(MessageType.PONG, response.type)
        assertEquals(0, tracker.pendingCount)
    }

    @Test
    fun `sin respuesta lanza timeout`() = runBlocking {
        val tracker = RequestTracker { }

        assertFailsWith<RequestTimeoutException> {
            tracker.request(MessageType.PING, timeoutMs = 100)
        }
        assertEquals(0, tracker.pendingCount)
    }

    @Test
    fun `un error del servidor se propaga`() = runBlocking {
        var reference: RequestTracker? = null
        val tracker = RequestTracker { message ->
            reference!!.complete(
                ProtocolMessage(
                    type = MessageType.ERROR,
                    requestId = message.requestId,
                    payload = ProtocolCodec.encodePayload(
                        ErrorPayload(
                            ServerError(ErrorCode.INVALID_CREDENTIALS, "Credenciales incorrectas."),
                        ),
                    ),
                ),
            )
        }
        reference = tracker

        val exception = assertFailsWith<ServerErrorException> {
            tracker.request(MessageType.AUTH_LOGIN, timeoutMs = 1_000)
        }

        assertEquals(ErrorCode.INVALID_CREDENTIALS, exception.error.code)
    }

    @Test
    fun `turn ended sin requestId cierra la liberacion pendiente`() = runBlocking {
        var reference: RequestTracker? = null
        val tracker = RequestTracker { message ->
            if (message.type == MessageType.TURN_RELEASE) {
                reference!!.complete(
                    ProtocolMessage(
                        type = MessageType.TURN_ENDED,
                        requestId = null,
                        payload = ProtocolCodec.encodePayload(
                            TurnEndedPayload(TurnEndReason.RELEASED),
                        ),
                    ),
                )
            }
        }
        reference = tracker

        val response = tracker.request(MessageType.TURN_RELEASE, timeoutMs = 1_000)

        assertEquals(MessageType.TURN_ENDED, response.type)
    }

    @Test
    fun `failAll cierra las peticiones pendientes`() = runBlocking {
        val tracker = RequestTracker { }

        val pending = async {
            runCatching { tracker.request(MessageType.PING, timeoutMs = 5_000) }
        }

        withTimeout(1_000) {
            while (tracker.pendingCount == 0) {
                delay(10)
            }
        }
        tracker.failAll(ConnectionClosedException())

        val result = pending.await()
        assertTrue(result.exceptionOrNull() is ConnectionClosedException)
        assertEquals(0, tracker.pendingCount)
    }
}
