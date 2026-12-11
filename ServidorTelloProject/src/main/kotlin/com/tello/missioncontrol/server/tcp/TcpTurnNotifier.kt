package com.tello.missioncontrol.server.tcp

import com.tello.missioncontrol.server.queue.TurnNotifier
import com.tello.missioncontrol.shared.protocol.ProtocolMessage
import org.slf4j.LoggerFactory

/**
 * Implementacion TCP de [TurnNotifier].
 *
 * Resuelve cada usuario contra el [SessionRegistry] y envia el mensaje por la
 * sesion activa. Un envio fallido se traduce en `false` para que el gestor de
 * turnos pueda descartar al candidato sin romper la transicion.
 */
class TcpTurnNotifier(
    private val registry: SessionRegistry,
) : TurnNotifier {

    private val logger = LoggerFactory.getLogger(TcpTurnNotifier::class.java)

    override suspend fun onlineUsernames(): Set<String> =
        registry.authenticatedSnapshot()
            .mapNotNull { session -> session.authenticatedUsername }
            .toSet()

    override suspend fun connectionIdOf(username: String): String? =
        registry.findByUsername(username)?.id

    override suspend fun send(username: String, message: ProtocolMessage): Boolean {
        val session = registry.findByUsername(username) ?: return false

        return try {
            session.send(message)
            true
        } catch (exception: Exception) {
            logger.debug(
                "No se pudo enviar {} a {}: {}",
                message.type,
                username,
                exception.message,
            )
            false
        }
    }
}
