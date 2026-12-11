package com.tello.missioncontrol.server.api

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Configuracion JSON de la API REST.
 *
 * `explicitNulls = true` mantiene los campos opcionales como `null` en el
 * cuerpo. El cuerpo se codifica primero a `String` y despues a bytes UTF-8; el
 * `Content-Length` de la respuesta debe ser `bytes.size`, no el numero de
 * caracteres.
 */
object ApiJson {

    val json: Json = Json {
        encodeDefaults = true
        explicitNulls = true
        ignoreUnknownKeys = true
    }

    /** Serializa [value] como JSON. */
    inline fun <reified T> encode(value: T): String = json.encodeToString(value)

    /** Serializa [value] y lo convierte a bytes UTF-8. */
    inline fun <reified T> encodeUtf8(value: T): ByteArray =
        encode(value).toByteArray(Charsets.UTF_8)
}
