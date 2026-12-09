package com.tello.missioncontrol.server.tcp

import java.util.concurrent.ConcurrentHashMap

/** Registro de las conexiones activas del servidor TCP. */
class SessionRegistry {

    private val sessions = ConcurrentHashMap<String, ClientSession>()

    val activeCount: Int
        get() = sessions.size

    fun add(session: ClientSession) {
        sessions[session.id] = session
    }

    fun remove(session: ClientSession) {
        sessions.remove(session.id)
    }

    /** Cierra la conexion con [id] si sigue activa. Devuelve true si la encontro. */
    fun closeById(id: String): Boolean {
        val session = sessions[id] ?: return false
        session.close()
        return true
    }

    fun snapshot(): List<ClientSession> = sessions.values.toList()

    fun closeAll() {
        snapshot().forEach { session -> session.close() }
    }
}
