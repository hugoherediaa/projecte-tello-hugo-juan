package com.tello.missioncontrol.server.tcp

import java.util.concurrent.ConcurrentHashMap

/** Registro de las conexiones activas del servidor TCP. */
class SessionRegistry {

    private val sessions = ConcurrentHashMap<String, ClientSession>()
    private val sessionsByUsername = ConcurrentHashMap<String, ClientSession>()

    val activeCount: Int
        get() = sessions.size

    fun add(session: ClientSession) {
        sessions[session.id] = session
    }

    fun remove(session: ClientSession) {
        sessions.remove(session.id)
        unbindUsername(session)
    }

    /** Indexa la sesion por su usuario autenticado. */
    fun bindUsername(session: ClientSession) {
        val username = session.authenticatedUsername ?: return
        sessionsByUsername[username] = session
    }

    /**
     * Quita el indice de usuario de [session].
     *
     * No borra una sesion nueva del mismo usuario: solo elimina la entrada si
     * sigue apuntando a esta conexion.
     */
    fun unbindUsername(session: ClientSession) {
        val username = session.authenticatedUsername ?: return
        sessionsByUsername.computeIfPresent(username) { _, current ->
            if (current.id == session.id) null else current
        }
    }

    fun findByUsername(username: String): ClientSession? = sessionsByUsername[username]

    fun authenticatedSnapshot(): List<ClientSession> = sessionsByUsername.values.toList()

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
