package com.tello.missioncontrol.server.queue

import com.tello.missioncontrol.server.security.TurnTokenService
import com.tello.missioncontrol.shared.protocol.ProtocolMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Collections
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TurnManagerSnapshotTest {

    private val notifier = FakeNotifier()
    private val managers = mutableListOf<TurnManager>()

    @AfterTest
    fun tearDown() {
        managers.forEach { manager -> manager.close() }
        managers.clear()
    }

    @Test
    fun `cola vacia devuelve snapshot vacio`() = runBlocking {
        val clock = fixedClock()
        val manager = newManager(clock = clock)

        val snapshot = manager.snapshot()

        assertTrue(snapshot.entries.isEmpty())
        assertNull(snapshot.activePilotUsername)
        assertNull(snapshot.activeTurnEndsAtEpochMs)
        assertNull(snapshot.activeSecondsRemaining)
        assertEquals(clock.millis(), snapshot.updatedAtEpochMs)
    }

    @Test
    fun `solo piloto devuelve turno activo sin entradas en espera`() = runBlocking {
        val clock = fixedClock()
        val manager = newManager(clock = clock)
        notifier.connect("alice")

        manager.join("alice", "conn-alice")
        val snapshot = manager.snapshot()

        assertEquals("alice", snapshot.activePilotUsername)
        assertEquals(clock.millis() + 60_000L, snapshot.activeTurnEndsAtEpochMs)
        assertEquals(60, snapshot.activeSecondsRemaining)
        assertTrue(snapshot.entries.isEmpty())
    }

    @Test
    fun `piloto y usuarios en espera usan posiciones 1-based`() = runBlocking {
        val clock = fixedClock()
        val manager = newManager(clock = clock)
        notifier.connect("alice")
        notifier.connect("bob")
        notifier.connect("carol")

        manager.join("alice", "conn-alice")
        manager.join("bob", "conn-bob")
        manager.join("carol", "conn-carol")
        val snapshot = manager.snapshot()

        assertEquals("alice", snapshot.activePilotUsername)
        assertEquals(60, snapshot.activeSecondsRemaining)
        assertEquals(listOf("bob", "carol"), snapshot.entries.map { it.username })
        assertEquals(listOf(1, 2), snapshot.entries.map { it.position })
        assertEquals(
            listOf(clock.millis(), clock.millis()),
            snapshot.entries.map { it.joinedAtEpochMs },
        )
    }

    @Test
    fun `la posicion en espera no cuenta al piloto activo`() = runBlocking {
        val clock = fixedClock()
        val manager = newManager(clock = clock)
        notifier.connect("alice")
        notifier.connect("bob")

        manager.join("alice", "conn-alice")
        manager.join("bob", "conn-bob")

        val snapshot = manager.snapshot()
        val bob = snapshot.entries.single()

        assertEquals("bob", bob.username)
        assertEquals(1, bob.position)
        // El estado publico por TCP sigue contando al piloto, la API no.
        assertEquals(2, manager.status("bob").queuePosition)
    }

    @Test
    fun `segundos restantes nunca son negativos`() = runBlocking {
        val clock = fixedClock()
        val manager = newManager(clock = clock)
        notifier.connect("alice")

        manager.join("alice", "conn-alice")
        clock.instant = clock.instant.plusSeconds(90)

        val snapshot = manager.snapshot()

        assertEquals("alice", snapshot.activePilotUsername)
        assertEquals(0, snapshot.activeSecondsRemaining)
        assertEquals(clock.millis(), snapshot.updatedAtEpochMs)
    }

    @Test
    fun `snapshot concurrente con join release y leave no lanza`() {
        runBlocking {
            val clock = fixedClock()
            val manager = newManager(clock = clock)
            val usernames = (1..8).map { index -> "user$index" }
            usernames.forEach { username -> notifier.connect(username) }
            val errors = Collections.synchronizedList(mutableListOf<Throwable>())

            coroutineScope {
                repeat(25) {
                    launch(Dispatchers.Default) {
                        runCatching { manager.snapshot() }
                            .onFailure { error -> errors += error }
                    }
                }

                usernames.forEachIndexed { index, username ->
                    launch(Dispatchers.Default) {
                        runCatching {
                            manager.join(username, "conn-$username")
                            manager.snapshot()
                            val token = manager.activeTurnToken()
                            if (token != null) {
                                manager.release(username, "conn-$username", token.value)
                            }
                            if (index % 2 == 0) {
                                manager.leave(username)
                            }
                        }.onFailure { error -> errors += error }
                    }
                }
            }

            assertTrue(errors.isEmpty(), "El snapshot concurrente lanzo: $errors")

            val finalSnapshot = manager.snapshot()
            assertTrue(finalSnapshot.updatedAtEpochMs >= clock.millis() - 1_000)
            finalSnapshot.entries.forEachIndexed { index, entry ->
                assertEquals(index + 1, entry.position)
            }
            finalSnapshot.activePilotUsername?.let { active ->
                assertNotNull(finalSnapshot.activeTurnEndsAtEpochMs)
                assertNotNull(finalSnapshot.activeSecondsRemaining)
                assertTrue(finalSnapshot.activeSecondsRemaining >= 0)
                assertTrue(finalSnapshot.entries.none { it.username == active })
            }
        }
    }

    private fun newManager(
        clock: Clock = Clock.systemUTC(),
        tokens: TurnTokenService = TurnTokenService(turnDurationSeconds = 60, clock = clock),
    ): TurnManager = TurnManager(
        queue = TurnQueue(),
        turnTokens = tokens,
        notifier = notifier,
        clock = clock,
    ).also { managers += it }

    private fun fixedClock(): MutableClock =
        MutableClock(Instant.parse("2026-01-01T00:00:00Z"))

    private class MutableClock(
        var instant: Instant,
    ) : Clock() {

        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = instant
    }

    private class FakeNotifier : TurnNotifier {

        private val connections = LinkedHashMap<String, String>()
        private val rejected = mutableSetOf<String>()

        fun connect(username: String, connectionId: String = "conn-$username") {
            connections[username] = connectionId
        }

        fun disconnect(username: String) {
            connections.remove(username)
        }

        fun reject(username: String) {
            rejected += username
        }

        override suspend fun onlineUsernames(): Set<String> = connections.keys.toSet()

        override suspend fun connectionIdOf(username: String): String? = connections[username]

        override suspend fun send(username: String, message: ProtocolMessage): Boolean =
            username in connections && username !in rejected
    }
}
