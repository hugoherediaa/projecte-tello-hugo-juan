package com.tello.missioncontrol.server.queue

import com.tello.missioncontrol.server.history.TurnHistoryStore
import com.tello.missioncontrol.server.security.TurnTokenService
import com.tello.missioncontrol.shared.protocol.MessageType
import com.tello.missioncontrol.shared.protocol.ProtocolMessage
import com.tello.missioncontrol.shared.protocol.TurnEndReason
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class TurnManagerHistoryTest {

    private val notifier = FakeNotifier()
    private val managers = mutableListOf<TurnManager>()
    private val histories = mutableListOf<TurnHistoryStore>()

    @AfterTest
    fun tearDown() = runBlocking {
        managers.forEach { manager -> manager.close() }
        histories.forEach { history -> history.close() }
        managers.clear()
        histories.clear()
    }

    @Test
    fun `liberacion registra RELEASED con siguiente piloto`() = runBlocking {
        val clock = fixedClock()
        val history = newHistory()
        val manager = newManager(clock = clock, history = history)
        notifier.connect("alice")
        notifier.connect("bob")
        manager.join("alice", "conn-alice")
        manager.join("bob", "conn-bob")
        val token = assertNotNull(manager.activeTurnToken())

        manager.release("alice", "conn-alice", token.value)

        val entry = history.recent(10).entries.single()
        assertEquals("alice", entry.username)
        assertEquals(TurnEndReason.RELEASED, entry.endReason)
        assertEquals("bob", entry.nextPilotUsername)
    }

    @Test
    fun `liberacion sin siguiente deja next pilot nulo`() = runBlocking {
        val clock = fixedClock()
        val history = newHistory()
        val manager = newManager(clock = clock, history = history)
        notifier.connect("alice")
        manager.join("alice", "conn-alice")
        val token = assertNotNull(manager.activeTurnToken())

        manager.release("alice", "conn-alice", token.value)

        val entry = history.recent(10).entries.single()
        assertEquals(TurnEndReason.RELEASED, entry.endReason)
        assertNull(entry.nextPilotUsername)
    }

    @Test
    fun `expiracion registra EXPIRED`() = runBlocking {
        val history = newHistory()
        val manager = newManager(
            tokens = TurnTokenService(turnDurationMillis = 200, clock = Clock.systemUTC()),
            history = history,
        )
        notifier.connect("alice")
        notifier.connect("bob")
        manager.join("alice", "conn-alice")
        manager.join("bob", "conn-bob")

        awaitTurnEnded("alice")

        val entry = history.recent(10).entries.single()
        assertEquals("alice", entry.username)
        assertEquals(TurnEndReason.EXPIRED, entry.endReason)
        assertEquals("bob", entry.nextPilotUsername)
    }

    @Test
    fun `desconexion registra DISCONNECTED`() = runBlocking {
        val clock = fixedClock()
        val history = newHistory()
        val manager = newManager(clock = clock, history = history)
        notifier.connect("alice")
        notifier.connect("bob")
        manager.join("alice", "conn-alice")
        manager.join("bob", "conn-bob")

        notifier.disconnect("alice")
        manager.onDisconnected("alice", "conn-alice")

        val entry = history.recent(10).entries.single()
        assertEquals("alice", entry.username)
        assertEquals(TurnEndReason.DISCONNECTED, entry.endReason)
        assertEquals("bob", entry.nextPilotUsername)
    }

    @Test
    fun `usuarios en espera no generan historial`() = runBlocking {
        val history = newHistory()
        val manager = newManager(history = history)
        notifier.connect("alice")
        notifier.connect("bob")
        manager.join("alice", "conn-alice")
        manager.join("bob", "conn-bob")

        notifier.disconnect("bob")
        manager.onDisconnected("bob", "conn-bob")

        assertEquals(0, history.recent(10).total)
    }

    @Test
    fun `TURN_GRANTED fallido no genera historial`() = runBlocking {
        val history = newHistory()
        val manager = newManager(history = history)
        notifier.connect("alice")
        notifier.reject("alice")

        manager.join("alice", "conn-alice")

        assertNull(manager.activeTurnToken())
        assertEquals(0, history.recent(10).total)
    }

    @Test
    fun `apagado con turno activo no publica entrada completada`() = runBlocking {
        val history = newHistory()
        val manager = newManager(history = history)
        notifier.connect("alice")
        manager.join("alice", "conn-alice")

        manager.close()

        assertEquals(0, history.recent(10).total)
    }

    private fun newHistory(maxEntries: Int = 10): TurnHistoryStore =
        TurnHistoryStore(maxEntries = maxEntries).also { histories += it }

    private fun newManager(
        clock: Clock = Clock.systemUTC(),
        tokens: TurnTokenService = TurnTokenService(turnDurationSeconds = 60, clock = clock),
        history: TurnHistoryStore = newHistory(),
    ): TurnManager = TurnManager(
        queue = TurnQueue(),
        turnTokens = tokens,
        notifier = notifier,
        clock = clock,
        history = history,
    ).also { managers += it }

    private suspend fun awaitTurnEnded(username: String) {
        withTimeout(5_000) {
            while (notifier.last(username, MessageType.TURN_ENDED) == null) {
                delay(10)
            }
        }
    }

    private fun fixedClock(): Clock = MutableClock(Instant.parse("2026-01-01T00:00:00Z"))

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
        private val attempts = mutableListOf<SentMessage>()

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

        override suspend fun send(username: String, message: ProtocolMessage): Boolean {
            attempts += SentMessage(username, message)
            return username in connections && username !in rejected
        }

        fun messages(username: String, type: MessageType): List<ProtocolMessage> =
            attempts
                .filter { it.username == username && it.message.type == type }
                .map { it.message }

        fun last(username: String, type: MessageType): ProtocolMessage? =
            messages(username, type).lastOrNull()

        private data class SentMessage(
            val username: String,
            val message: ProtocolMessage,
        )
    }
}
