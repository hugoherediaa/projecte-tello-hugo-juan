package com.tello.missioncontrol.shared.protocol

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * Sobre comun de todos los mensajes del protocolo.
 *
 * El contenido concreto viaja en [payload] y depende de [type]. Los payloads
 * tipados se definen en los modelos compartidos y en [Payloads.kt].
 */
@Serializable
data class ProtocolMessage(
    val type: MessageType,
    val requestId: String? = null,
    val sessionToken: String? = null,
    val payload: JsonObject = JsonObject(emptyMap()),
) {
    override fun toString(): String =
        "ProtocolMessage(type=$type, requestId=$requestId)"
}
