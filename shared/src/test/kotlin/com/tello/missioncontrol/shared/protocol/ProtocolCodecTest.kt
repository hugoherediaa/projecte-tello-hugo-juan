package com.tello.missioncontrol.shared.protocol

import com.tello.missioncontrol.shared.models.Credentials
import com.tello.missioncontrol.shared.models.ErrorCode
import com.tello.missioncontrol.shared.models.ServerError
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProtocolCodecTest {

    @Test
    fun `ping hace round trip`() {
        val original = ProtocolMessage(
            type = MessageType.PING,
            requestId = "req-1",
        )

        val decoded = ProtocolCodec.decode(ProtocolCodec.encode(original))

        assertEquals(MessageType.PING, decoded.type)
        assertEquals("req-1", decoded.requestId)
        assertEquals(JsonObject(emptyMap()), decoded.payload)
    }

    @Test
    fun `payload tipado hace round trip`() {
        val credentials = Credentials(username = "hugo", password = "secreto")
        val original = ProtocolMessage(
            type = MessageType.AUTH_LOGIN,
            requestId = "req-2",
            payload = ProtocolCodec.encodePayload(credentials),
        )

        val decoded = ProtocolCodec.decode(ProtocolCodec.encode(original))

        assertEquals(credentials, ProtocolCodec.decodePayload<Credentials>(decoded))
    }

    @Test
    fun `ignora campos desconocidos`() {
        val line = """{"type":"PING","requestId":"req-3","extra":true,"payload":{}}"""

        val decoded = ProtocolCodec.decode(line)

        assertEquals(MessageType.PING, decoded.type)
        assertEquals("req-3", decoded.requestId)
    }

    @Test
    fun `tipo desconocido produce unsupported type`() {
        val exception = assertFailsWith<ProtocolException> {
            ProtocolCodec.decode("""{"type":"NO_EXISTE","requestId":"req-4","payload":{}}""")
        }

        assertEquals(ErrorCode.UNSUPPORTED_TYPE, exception.code)
        assertEquals("req-4", exception.requestId)
    }

    @Test
    fun `json invalido produce malformed message`() {
        val exception = assertFailsWith<ProtocolException> {
            ProtocolCodec.decode("{no es json}")
        }

        assertEquals(ErrorCode.MALFORMED_MESSAGE, exception.code)
        assertNull(exception.requestId)
    }

    @Test
    fun `mensaje sin type produce malformed message`() {
        val exception = assertFailsWith<ProtocolException> {
            ProtocolCodec.decode("""{"requestId":"req-5","payload":{}}""")
        }

        assertEquals(ErrorCode.MALFORMED_MESSAGE, exception.code)
        assertEquals("req-5", exception.requestId)
    }

    @Test
    fun `el payload vacio se serializa como objeto`() {
        val encoded = ProtocolCodec.encode(
            ProtocolMessage(type = MessageType.PONG, requestId = "req-6"),
        )

        assertTrue(encoded.contains("\"payload\":{}"))
    }

    @Test
    fun `el payload de error hace round trip`() {
        val error = ServerError(
            code = ErrorCode.NOT_IMPLEMENTED,
            message = "Todavia no implementado.",
        )
        val payload = ProtocolCodec.encodePayload(ErrorPayload(error))
        val message = ProtocolMessage(
            type = MessageType.ERROR,
            requestId = "req-7",
            payload = payload,
        )

        val decoded = ProtocolCodec.decode(ProtocolCodec.encode(message))

        assertEquals(error, ProtocolCodec.decodePayload<ErrorPayload>(decoded).error)
    }
}
