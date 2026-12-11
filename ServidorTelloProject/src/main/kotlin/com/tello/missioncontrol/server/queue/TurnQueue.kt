package com.tello.missioncontrol.server.queue

import com.tello.missioncontrol.shared.models.QueueEntry
import com.tello.missioncontrol.shared.models.QueueSnapshot
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Resultado de intentar entrar en la cola. */
sealed interface JoinResult {

    /** El usuario se ha añadido al final de la cola. */
    data class Joined(val position: Int) : JoinResult

    /** El usuario ya estaba en la cola; [position] es la que ya tenia. */
    data class AlreadyJoined(val position: Int) : JoinResult
}

/**
 * Cola FIFO de participantes en memoria.
 *
 * Solo conoce usernames y timestamps: no sabe nada de TCP, sesiones ni tokens.
 * El [Mutex] serializa los accesos para que dos entradas simultaneas no rompan
 * el orden de llegada.
 */
class TurnQueue {

    private val mutex = Mutex()

    // LinkedHashMap conserva el orden de insercion, que es el orden FIFO.
    private val waiting = LinkedHashMap<String, Long>()

    /** Numero de usuarios en espera. */
    suspend fun size(): Int = mutex.withLock { waiting.size }

    /**
     * Añade [username] al final de la cola si no estaba.
     *
     * [nowMs] es el instante de llegada y se conserva en el snapshot. No se
     * altera si el usuario ya estaba en la cola.
     */
    suspend fun join(username: String, nowMs: Long): JoinResult = mutex.withLock {
        require(username.isNotBlank()) { "El username no puede estar vacio." }

        val existingPosition = positionOfLocked(username)
        if (existingPosition != null) {
            return@withLock JoinResult.AlreadyJoined(existingPosition)
        }

        waiting[username] = nowMs
        JoinResult.Joined(waiting.size)
    }

    /** Saca a [username] de la cola. Devuelve true si estaba. */
    suspend fun leave(username: String): Boolean = remove(username)

    /** Saca a [username] de la cola. Devuelve true si estaba. */
    suspend fun remove(username: String): Boolean = mutex.withLock {
        if (waiting.remove(username) != null) {
            true
        } else {
            false
        }
    }

    /**
     * Extrae y devuelve el primero de la cola, o null si esta vacia.
     *
     * El usuario extraido deja de estar en la cola: si la concesion del turno
     * falla, el llamador debe descartarlo y volver a hacer [poll].
     */
    suspend fun poll(): String? = mutex.withLock {
        val first = waiting.keys.firstOrNull() ?: return@withLock null
        waiting.remove(first)
        first
    }

    /** Posicion 1-based de [username], o null si no esta en la cola. */
    suspend fun positionOf(username: String): Int? = mutex.withLock {
        positionOfLocked(username)
    }

    /**
     * Fotografia de la cola en [nowMs].
     *
     * [activePilotUsername] lo aporta el llamador (normalmente el gestor de
     * turnos); la cola no lo conoce.
     */
    suspend fun snapshot(
        activePilotUsername: String?,
        nowMs: Long,
    ): QueueSnapshot = mutex.withLock {
        val entries = waiting.entries.mapIndexed { index, entry ->
            QueueEntry(
                username = entry.key,
                position = index + 1,
                joinedAtEpochMs = entry.value,
            )
        }

        QueueSnapshot(
            entries = entries,
            activePilotUsername = activePilotUsername,
            updatedAtEpochMs = nowMs,
        )
    }

    private fun positionOfLocked(username: String): Int? {
        var position = 0
        for (queuedUsername in waiting.keys) {
            position++
            if (queuedUsername == username) {
                return position
            }
        }
        return null
    }
}
