package com.tello.missioncontrol.server.history

import com.tello.missioncontrol.server.security.TurnTokenService
import com.tello.missioncontrol.shared.protocol.TurnEndReason
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TurnHistoryStoreTest {

    @Test
    fun `start sin end no aparece en recent`() = runBlocking {
        val store = TurnHistoryStore(maxEntries = 10)

        assertNotNull(store.start("alice", 1_000, 61_000))

        val page = store.recent(10)
        assertEquals(0, page.total)
        assertTrue(page.entries.isEmpty())
    }

    @Test
    fun `end publica el turno completado`() = runBlocking {
        val store = TurnHistoryStore(maxEntries = 10)
        val turnId = assertNotNull(store.start("alice", 1_000, 61_000))

        store.end(
            turnId = turnId,
            endedAtEpochMs = 61_000,
            endReason = TurnEndReason.EXPIRED,
            nextPilotUsername = "bob",
        )

        val page = store.recent(10)
        assertEquals(1, page.total)
        val entry = page.entries.single()
        assertEquals(turnId, entry.turnId)
        assertEquals("alice", entry.username)
        assertEquals(1_000, entry.grantedAtEpochMs)
        assertEquals(61_000, entry.endedAtEpochMs)
        assertEquals(60, entry.durationSeconds)
        assertEquals(TurnEndReason.EXPIRED, entry.endReason)
        assertEquals("bob", entry.nextPilotUsername)
    }

    @Test
    fun `end desconocido o nulo no lanza ni publica`() = runBlocking {
        val store = TurnHistoryStore(maxEntries = 10)

        store.end(null, 1_000, TurnEndReason.RELEASED, null)
        store.end("desconocido", 1_000, TurnEndReason.RELEASED, null)

        assertEquals(0, store.recent(10).total)
    }

    @Test
    fun `REPLACED no se publica`() = runBlocking {
        val store = TurnHistoryStore(maxEntries = 10)
        val turnId = assertNotNull(store.start("alice", 1_000, 61_000))

        assertFailsWith<IllegalArgumentException> {
            store.end(turnId, 61_000, TurnEndReason.REPLACED, null)
        }
        assertEquals(0, store.recent(10).total)
    }

    @Test
    fun `buffer circular descarta los mas antiguos`() = runBlocking {
        val store = TurnHistoryStore(maxEntries = 2)

        listOf("a", "b", "c").forEachIndexed { index, username ->
            val turnId = assertNotNull(
                store.start(username, index * 1_000L, index * 1_000L + 60_000),
            )
            store.end(
                turnId = turnId,
                endedAtEpochMs = (index + 1) * 1_000L,
                endReason = TurnEndReason.RELEASED,
                nextPilotUsername = null,
            )
        }

        val page = store.recent(10)
        assertEquals(2, page.total)
        assertEquals(listOf("c", "b"), page.entries.map { it.username })
    }

    @Test
    fun `orden descendente por fin y desempate por secuencia`() = runBlocking {
        val store = TurnHistoryStore(maxEntries = 10)

        val first = assertNotNull(store.start("a", 0, 60_000))
        store.end(first, 5_000, TurnEndReason.RELEASED, null)
        val second = assertNotNull(store.start("b", 0, 60_000))
        store.end(second, 5_000, TurnEndReason.RELEASED, null)
        val third = assertNotNull(store.start("c", 0, 60_000))
        store.end(third, 7_000, TurnEndReason.RELEASED, null)

        val page = store.recent(10)
        assertEquals(listOf("c", "b", "a"), page.entries.map { it.username })
    }

    @Test
    fun `total refleja retenidos y limit recorta`() = runBlocking {
        val store = TurnHistoryStore(maxEntries = 10)

        repeat(3) { index ->
            val turnId = assertNotNull(store.start("u$index", 0, 60_000))
            store.end(turnId, (index + 1) * 1_000L, TurnEndReason.RELEASED, null)
        }

        val page = store.recent(1)
        assertEquals(3, page.total)
        assertEquals(1, page.entries.size)
        assertEquals("u2", page.entries.single().username)
    }

    @Test
    fun `turnId no es el valor del token de turno`() = runBlocking {
        val store = TurnHistoryStore(maxEntries = 10)
        val tokens = TurnTokenService(turnDurationSeconds = 60)
        val token = tokens.issue("alice", "conn-alice")

        val turnId = assertNotNull(
            store.start("alice", token.issuedAtEpochMs, token.expiresAtEpochMs),
        )

        assertNotEquals(token.value, turnId)
    }

    @Test
    fun `close descarta pendientes y deja de aceptar inicios`() = runBlocking {
        val store = TurnHistoryStore(maxEntries = 10)

        assertNotNull(store.start("alice", 0, 60_000))
        store.close()

        assertEquals(0, store.recent(10).total)
        assertNull(store.start("bob", 0, 60_000))
    }

    @Test
    fun `duracion nunca es negativa`() = runBlocking {
        val store = TurnHistoryStore(maxEntries = 10)
        val turnId = assertNotNull(store.start("alice", 10_000, 70_000))

        store.end(turnId, 5_000, TurnEndReason.RELEASED, null)

        assertEquals(0, store.recent(10).entries.single().durationSeconds)
    }

    @Test
    fun `maxEntries y limit deben ser positivos`() = runBlocking {
        assertFailsWith<IllegalArgumentException> {
            TurnHistoryStore(maxEntries = 0)
        }

        val store = TurnHistoryStore(maxEntries = 10)
        assertFailsWith<IllegalArgumentException> {
            store.recent(0)
        }
    }
}
