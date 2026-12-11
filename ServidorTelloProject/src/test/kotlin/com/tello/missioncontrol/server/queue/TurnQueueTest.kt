package com.tello.missioncontrol.server.queue

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TurnQueueTest {

    private val queue = TurnQueue()

    @Test
    fun `cola FIFO con tres usuarios`() = runBlocking {
        assertEquals(JoinResult.Joined(1), queue.join("alice", 1_000))
        assertEquals(JoinResult.Joined(2), queue.join("bob", 2_000))
        assertEquals(JoinResult.Joined(3), queue.join("carol", 3_000))
        assertEquals(3, queue.size())

        assertEquals("alice", queue.poll())
        assertEquals("bob", queue.poll())
        assertEquals("carol", queue.poll())
        assertNull(queue.poll())
        assertEquals(0, queue.size())
    }

    @Test
    fun `join duplicado no altera la cola`() = runBlocking {
        queue.join("alice", 1_000)
        queue.join("bob", 2_000)

        val result = queue.join("alice", 9_000)

        assertEquals(JoinResult.AlreadyJoined(1), result)
        assertEquals(2, queue.size())
        assertEquals(1, queue.positionOf("alice"))
        assertEquals(2, queue.positionOf("bob"))

        val snapshot = queue.snapshot(activePilotUsername = null, nowMs = 10_000)
        assertEquals(listOf("alice", "bob"), snapshot.entries.map { it.username })
        assertEquals(1_000, snapshot.entries.first().joinedAtEpochMs)
    }

    @Test
    fun `leave del primero reordena posiciones`() = runBlocking {
        queue.join("alice", 1_000)
        queue.join("bob", 2_000)
        queue.join("carol", 3_000)

        assertTrue(queue.leave("alice"))
        assertFalse(queue.leave("alice"))

        assertNull(queue.positionOf("alice"))
        assertEquals(1, queue.positionOf("bob"))
        assertEquals(2, queue.positionOf("carol"))
        assertEquals(2, queue.size())

        val snapshot = queue.snapshot(activePilotUsername = null, nowMs = 4_000)
        assertEquals(
            listOf(
                "bob" to 1,
                "carol" to 2,
            ),
            snapshot.entries.map { it.username to it.position },
        )
    }

    @Test
    fun `snapshot con y sin piloto`() = runBlocking {
        queue.join("alice", 1_000)
        queue.join("bob", 2_000)

        val withoutPilot = queue.snapshot(activePilotUsername = null, nowMs = 5_000)

        assertEquals(2, withoutPilot.entries.size)
        assertNull(withoutPilot.activePilotUsername)
        assertEquals(5_000, withoutPilot.updatedAtEpochMs)

        val withPilot = queue.snapshot(activePilotUsername = "carol", nowMs = 6_000)

        assertEquals("carol", withPilot.activePilotUsername)
        assertEquals(6_000, withPilot.updatedAtEpochMs)
        assertEquals(listOf("alice", "bob"), withPilot.entries.map { it.username })
    }

    @Test
    fun `cola vacia`() = runBlocking {
        assertEquals(0, queue.size())
        assertNull(queue.poll())
        assertNull(queue.positionOf("alice"))
        assertFalse(queue.remove("alice"))

        val snapshot = queue.snapshot(activePilotUsername = null, nowMs = 7_000)

        assertTrue(snapshot.entries.isEmpty())
        assertNull(snapshot.activePilotUsername)
        assertEquals(7_000, snapshot.updatedAtEpochMs)
    }

    @Test
    fun `joinedAtEpochMs se conserva`() = runBlocking {
        queue.join("alice", 1_000)
        queue.join("bob", 2_000)

        assertEquals(1_000, queue.snapshot(null, 8_000).entries[0].joinedAtEpochMs)
        assertEquals(2_000, queue.snapshot(null, 8_000).entries[1].joinedAtEpochMs)

        queue.remove("alice")

        val snapshot = queue.snapshot(activePilotUsername = "alice", nowMs = 9_000)
        assertEquals(1, snapshot.entries.size)
        assertEquals("bob", snapshot.entries.single().username)
        assertEquals(2_000, snapshot.entries.single().joinedAtEpochMs)
    }
}
