package com.tello.missioncontrol.server.tcp

import com.tello.missioncontrol.shared.protocol.ProtocolConstants
import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Se lanza cuando una linea supera el limite permitido por el protocolo. */
class LineTooLongException(maxBytes: Int) :
    Exception("La linea supera el maximo de $maxBytes bytes.")

/**
 * Lee lineas UTF-8 de un stream sin superar [maxBytes].
 *
 * Acepta `\n` y `\r\n`. Si el stream termina sin salto de linea devuelve el
 * contenido parcial para que el codec pueda reportarlo como error.
 */
class BoundedLineReader(
    private val input: InputStream,
    private val maxBytes: Int = ProtocolConstants.MAX_MESSAGE_BYTES,
) {

    fun readLine(): String? {
        val buffer = ByteArrayOutputStream()

        while (true) {
            val next = input.read()

            if (next == -1) {
                if (buffer.size() == 0) {
                    return null
                }
                return decode(buffer)
            }

            if (next == '\n'.code) {
                return decode(buffer)
            }

            buffer.write(next)

            if (buffer.size() > maxBytes) {
                throw LineTooLongException(maxBytes)
            }
        }
    }

    private fun decode(buffer: ByteArrayOutputStream): String {
        val bytes = buffer.toByteArray()
        val length = if (bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()) {
            bytes.size - 1
        } else {
            bytes.size
        }

        return String(bytes, 0, length, Charsets.UTF_8)
    }
}
