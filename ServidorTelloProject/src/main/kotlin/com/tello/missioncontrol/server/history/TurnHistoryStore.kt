package com.tello.missioncontrol.server.history

import com.tello.missioncontrol.shared.protocol.TurnEndReason
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * Historial de turnos completados en memoria.
 *
 * Solo publica entradas cerradas con [end]: un turno iniciado y no finalizado
 * nunca aparece en [recent]. El buffer circular conserva como maximo
 * [maxEntries] entradas, descartando las mas antiguas.
 *
 * No guarda tokens, contrasenas ni `connectionId`; el [turnId] es un UUID opaco
 * generado por este store y es distinto del valor de `TurnToken`.
 */
class TurnHistoryStore(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) : TurnHistoryRecorder {

    init {
        require(maxEntries > 0) { "maxEntries debe ser positivo." }
    }

    private val mutex = Mutex()
    private val pending = HashMap<String, PendingTurn>()
    private val completed = ArrayDeque<CompletedTurn>()
    private var completionSequence = 0L
    private var closed = false

    override suspend fun start(
        username: String,
        grantedAtEpochMs: Long,
        expiresAtEpochMs: Long,
    ): String? {
        require(username.isNotBlank()) { "El username no puede estar vacio." }
        require(expiresAtEpochMs >= grantedAtEpochMs) {
            "El fin del turno no puede ser anterior a su concesion."
        }

        return mutex.withLock {
            if (closed) {
                return@withLock null
            }

            val turnId = UUID.randomUUID().toString()
            pending[turnId] = PendingTurn(
                username = username,
                grantedAtEpochMs = grantedAtEpochMs,
            )
            turnId
        }
    }

    override suspend fun end(
        turnId: String?,
        endedAtEpochMs: Long,
        endReason: TurnEndReason,
        nextPilotUsername: String?,
    ) {
        if (turnId == null) {
            return
        }
        require(endReason != TurnEndReason.REPLACED) {
            "REPLACED queda reservado y no se publica en esta fase."
        }

        mutex.withLock {
            val turn = pending.remove(turnId) ?: return@withLock
            completionSequence += 1
            completed.addLast(
                CompletedTurn(
                    entry = TurnHistoryEntry(
                        turnId = turnId,
                        username = turn.username,
                        grantedAtEpochMs = turn.grantedAtEpochMs,
                        endedAtEpochMs = endedAtEpochMs,
                        durationSeconds = durationSeconds(
                            grantedAtEpochMs = turn.grantedAtEpochMs,
                            endedAtEpochMs = endedAtEpochMs,
                        ),
                        endReason = endReason,
                        nextPilotUsername = nextPilotUsername,
                    ),
                    sequence = completionSequence,
                ),
            )
            while (completed.size > maxEntries) {
                completed.removeFirst()
            }
        }
    }

    /**
     * Devuelve hasta [limit] turnos completados, del mas reciente al mas antiguo.
     *
     * [TurnHistoryPage.total] es el numero de turnos completados retenidos, no
     * el numero devuelto ni el total historico desde el arranque.
     */
    suspend fun recent(limit: Int): TurnHistoryPage {
        require(limit > 0) { "El limite debe ser positivo." }

        return mutex.withLock {
            val ordered = completed.sortedWith(
                compareByDescending<CompletedTurn> { it.entry.endedAtEpochMs }
                    .thenByDescending { it.sequence },
            )

            TurnHistoryPage(
                total = completed.size,
                entries = ordered.take(limit).map { it.entry },
            )
        }
    }

    /** Descarta los turnos pendientes sin publicarlos y deja de aceptar inicios. */
    suspend fun close() {
        mutex.withLock {
            closed = true
            pending.clear()
        }
    }

    private fun durationSeconds(grantedAtEpochMs: Long, endedAtEpochMs: Long): Int {
        val millis = (endedAtEpochMs - grantedAtEpochMs).coerceAtLeast(0L)
        return (millis / 1000L)
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt()
    }

    private data class PendingTurn(
        val username: String,
        val grantedAtEpochMs: Long,
    )

    private data class CompletedTurn(
        val entry: TurnHistoryEntry,
        val sequence: Long,
    )

    companion object {
        const val DEFAULT_MAX_ENTRIES = 200
    }
}
