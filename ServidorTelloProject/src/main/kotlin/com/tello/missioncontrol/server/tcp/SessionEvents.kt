package com.tello.missioncontrol.server.tcp

/**
 * Aviso de que una conexion autenticada se ha cerrado.
 *
 * El servidor lo usa para que el gestor de turnos libere la cola y el turno del
 * usuario que se ha ido. La sesion ya esta desvinculada del registro cuando se
 * invoca el listener.
 */
fun interface SessionCloseListener {

    suspend fun onClosed(session: ClientSession)
}
