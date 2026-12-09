package com.tello.missioncontrol.server.queue

import com.tello.missioncontrol.shared.protocol.ProtocolMessage

/**
 * Canal de salida del gestor de turnos hacia los clientes.
 *
 * La implementacion real vive en el paquete `tcp` y resuelve el usuario contra
 * el registro de sesiones. Los tests usan una implementacion en memoria.
 */
interface TurnNotifier {

    /** Usuarios autenticados y conectados en este momento. */
    suspend fun onlineUsernames(): Set<String>

    /**
     * Conexion actual de [username], o null si ya no esta conectado.
     *
     * El token de turno se liga a la conexion, por eso el gestor necesita
     * resolverla al conceder el turno.
     */
    suspend fun connectionIdOf(username: String): String?

    /**
     * Envia [message] al usuario [username].
     *
     * Devuelve false si el usuario ya no esta conectado o si el envio falla. No
     * lanza excepciones: una difusion rota no debe bloquear la transicion.
     */
    suspend fun send(username: String, message: ProtocolMessage): Boolean
}
