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

    fun snapshot(): List<ClientSession> = sessions.values.toList()

    fun closeAll() {
        snapshot().forEach { session -> session.close() }
    }
}
