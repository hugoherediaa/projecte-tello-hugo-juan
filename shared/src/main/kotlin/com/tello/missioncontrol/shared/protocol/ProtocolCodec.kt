package com.tello.missioncontrol.shared.protocol

import com.tello.missioncontrol.shared.models.ErrorCode
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

/**
 * Codificacion y decodificacion del contrato TCP.
 *
 * El servidor y el cliente deben usar esta misma implementacion para que el
 * framing y los payloads se interpreten igual.
 */
object ProtocolCodec {

    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun encode(message: ProtocolMessage): String =
        json.encodeToString(ProtocolMessage.serializer(), message)

    fun decode(line: String): ProtocolMessage {
        val element = try {
            json.parseToJsonElement(line)
        } catch (exception: SerializationException) {
            throw ProtocolException(
                code = ErrorCode.MALFORMED_MESSAGE,
                message = "El mensaje no es JSON valido.",
            )
        }

        val messageObject = element as? JsonObject
            ?: throw ProtocolException(
                code = ErrorCode.MALFORMED_MESSAGE,
                message = "El mensaje debe ser un objeto JSON.",
            )

        val requestId = messageObject.stringOrNull("requestId")
        val typeName = messageObject.stringOrNull("type")
            ?: throw ProtocolException(
                code = ErrorCode.MALFORMED_MESSAGE,
                message = "Falta el campo type.",
                requestId = requestId,
            )

        val type = MessageType.entries.firstOrNull { it.name == typeName }
            ?: throw ProtocolException(
                code = ErrorCode.UNSUPPORTED_TYPE,
                message = "Tipo de mensaje desconocido: $typeName",
                requestId = requestId,
            )

        return try {
            json.decodeFromJsonElement(ProtocolMessage.serializer(), messageObject)
        } catch (exception: SerializationException) {
            throw ProtocolException(
                code = ErrorCode.MALFORMED_MESSAGE,
                message = "El mensaje no cumple el contrato.",
                requestId = requestId,
            )
        }
    }

    inline fun <reified T> encodePayload(value: T): JsonObject =
        json.encodeToJsonElement(value).jsonObject

    inline fun <reified T> decodePayload(message: ProtocolMessage): T =
        json.decodeFromJsonElement(message.payload)

    private fun JsonObject.stringOrNull(name: String): String? =
        (this[name] as? JsonPrimitive)?.contentOrNull
}
