package com.tello.missioncontrol.server.queue

import com.tello.missioncontrol.server.security.TurnTokenService
import com.tello.missioncontrol.shared.models.ParticipantState
import com.tello.missioncontrol.shared.models.TurnEndReason
import com.tello.missioncontrol.shared.protocol.MessageType
import com.tello.missioncontrol.shared.protocol.ProtocolCodec
import com.tello.missioncontrol.shared.protocol.ProtocolMessage
import com.tello.missioncontrol.shared.protocol.TurnEndedPayload
import com.tello.missioncontrol.shared.protocol.TurnGrantedPayload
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
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TurnManagerTest {

    private val notifier = FakeNotifier()
    private val managers = mutableListOf<TurnManager>()

    @AfterTest
    fun tearDown() {
        managers.forEach { manager -> manager.close() }
        managers.clear()
    }

    @Test
    fun `concesion inmediata al primero`() = runBlocking {
        val clock = fixedClock()
        val tokens = TurnTokenService(turnDurationSeconds = 60, clock = clock)
        val manager = newManager(tokens = tokens, clock = clock)
        notifier.connect("alice")

        val outcome = manager.join("alice", "conn-alice")

        val joined = assertIs<QueueJoinOutcome.Joined>(outcome)
        assertEquals(ParticipantState.PILOTING, joined.state.state)
        assertEquals(60, joined.state.sessionSecondsRemaining)

        val granted = ProtocolCodec.decodePayload<TurnGrantedPayload>(
            assertNotNull(notifier.last("alice", MessageType.TURN_GRANTED)),
        )
        assertEquals("alice", granted.turnToken.username)
        assertEquals(60, granted.turnToken.sessionSeconds)
        assertEquals(ParticipantState.PILOTING, manager.status("alice").state)
    }

    @Test
    fun `segundo usuario en posicion 2`() = runBlocking {
        val clock = fixedClock()
        val manager = newManager(clock = clock)
        notifier.connect("alice")
        notifier.connect("bob")

        manager.join("alice", "conn-alice")
        val outcome = manager.join("bob", "conn-bob")

        val joined = assertIs<QueueJoinOutcome.Joined>(outcome)
        assertEquals(ParticipantState.WAITING, joined.state.state)
        assertEquals(2, joined.state.queuePosition)
        assertEquals(120, joined.state.estimatedWaitSeconds)
        assertNull(joined.state.sessionSecondsRemaining)
    }

    @Test
    fun `liberacion concede al siguiente y no genera turn ended`() = runBlocking {
        val manager = newManager()
        notifier.connect("alice")
        notifier.connect("bob")
        manager.join("alice", "conn-alice")
        manager.join("bob", "conn-bob")
        val token = assertNotNull(manager.activeTokenForTest())

        val outcome = manager.release("alice", "conn-alice", token.value)

        val released = assertIs<TurnReleaseOutcome.Released>(outcome)
        assertEquals(ParticipantState.OBSERVING, released.state.state)
        assertEquals(ParticipantState.PILOTING, manager.status("bob").state)

        val granted = ProtocolCodec.decodePayload<TurnGrantedPayload>(
            assertNotNull(notifier.last("bob", MessageType.TURN_GRANTED)),
        )
        assertEquals("bob", granted.turnToken.username)
        assertTrue(notifier.messages("alice", MessageType.TURN_ENDED).isEmpty())
    }

    @Test
    fun `expiracion con turno corto concede al siguiente`() = runBlocking {
        val manager = newManager(
            tokens = TurnTokenService(turnDurationMillis = 300, clock = Clock.systemUTC()),
        )
        notifier.connect("alice")
        notifier.connect("bob")
        manager.join("alice", "conn-alice")
        manager.join("bob", "conn-bob")

        awaitTurnEnded("alice")

        val ended = ProtocolCodec.decodePayload<TurnEndedPayload>(
            assertNotNull(notifier.last("alice", MessageType.TURN_ENDED)),
        )
        assertEquals(TurnEndReason.EXPIRED, ended.reason)
        assertEquals("bob", ended.nextPilotUsername)
        assertEquals(ParticipantState.OBSERVING, manager.status("alice").state)
        assertEquals(ParticipantState.PILOTING, manager.status("bob").state)
    }

    @Test
    fun `desconexion del piloto concede al siguiente`() = runBlocking {
        val manager = newManager()
        notifier.connect("alice")
        notifier.connect("bob")
        manager.join("alice", "conn-alice")
        manager.join("bob", "conn-bob")

        notifier.disconnect("alice")
        manager.onDisconnected("alice", "conn-alice")

        assertEquals(ParticipantState.PILOTING, manager.status("bob").state)
        val ended = ProtocolCodec.decodePayload<TurnEndedPayload>(
            assertNotNull(notifier.last("alice", MessageType.TURN_ENDED)),
        )
        assertEquals(TurnEndReason.DISCONNECTED, ended.reason)
        assertEquals("bob", ended.nextPilotUsername)
    }

    @Test
    fun `desconexion de un usuario en espera lo elimina`() = runBlocking {
        val manager = newManager()
        notifier.connect("alice")
        notifier.connect("bob")
        notifier.connect("carol")
        manager.join("alice", "conn-alice")
        manager.join("bob", "conn-bob")
        manager.join("carol", "conn-carol")
        assertEquals(2, manager.status("bob").queuePosition)

        notifier.disconnect("bob")
        manager.onDisconnected("bob", "conn-bob")

        assertNull(manager.status("bob").queuePosition)
        assertEquals(1, manager.status("carol").queuePosition)
        assertEquals(ParticipantState.WAITING, manager.status("carol").state)
        assertEquals(ParticipantState.PILOTING, manager.status("alice").state)
    }

    @Test
    fun `join duplicado y join pilotando`() = runBlocking {
        val manager = newManager()
        notifier.connect("alice")
        notifier.connect("bob")
        manager.join("alice", "conn-alice")
        manager.join("bob", "conn-bob")

        val duplicate = manager.join("bob", "conn-bob")
        val duplicateState = assertIs<QueueJoinOutcome.AlreadyJoined>(duplicate)
        assertEquals(2, duplicateState.state.queuePosition)

        assertEquals(
            QueueJoinOutcome.AlreadyPiloting,
            manager.join("alice", "conn-alice"),
        )
    }

    @Test
    fun `leave de espera, de no encolado y de piloto`() = runBlocking {
        val manager = newManager()
        notifier.connect("alice")
        notifier.connect("bob")
        manager.join("alice", "conn-alice")
        manager.join("bob", "conn-bob")

        val left = assertIs<QueueLeaveOutcome.Left>(manager.leave("bob"))
        assertEquals(ParticipantState.OBSERVING, left.state.state)
        assertEquals(QueueLeaveOutcome.NotQueued, manager.leave("bob"))
        assertEquals(QueueLeaveOutcome.Piloting, manager.leave("alice"))
    }

    @Test
    fun `token caducado o revocado no permite liberar`() = runBlocking {
        val expiredManager = newManager(
            tokens = TurnTokenService(turnDurationMillis = 200, clock = Clock.systemUTC()),
        )
        notifier.connect("alice")
        expiredManager.join("alice", "conn-alice")
        val expiredToken = assertNotNull(expiredManager.activeTokenForTest())
        awaitTurnEnded("alice")

        assertEquals(
            TurnReleaseOutcome.InvalidToken,
            expiredManager.release("alice", "conn-alice", expiredToken.value),
        )

        val revokedManager = newManager()
        notifier.connect("bob")
        revokedManager.join("bob", "conn-bob")
        val revokedToken = assertNotNull(revokedManager.activeTokenForTest())
        assertTrue(revokedManager.revokeForTest(revokedToken.value))

        assertEquals(
            TurnReleaseOutcome.InvalidToken,
            revokedManager.release("bob", "conn-bob", revokedToken.value),
        )
    }

    @Test
    fun `token de otro usuario o conexion no permite liberar`() = runBlocking {
        val manager = newManager()
        notifier.connect("alice")
        notifier.connect("bob")
        manager.join("alice", "conn-alice")
        manager.join("bob", "conn-bob")
        val token = assertNotNull(manager.activeTokenForTest())

        assertEquals(
            TurnReleaseOutcome.NotYourTurn,
            manager.release("bob", "conn-bob", token.value),
        )
        assertEquals(
            TurnReleaseOutcome.NotYourTurn,
            manager.release("alice", "otra-conexion", token.value),
        )
        assertEquals(ParticipantState.PILOTING, manager.status("alice").state)
    }

    @Test
    fun `carrera liberacion vs expiracion`() = runBlocking {
        val manager = newManager(
            tokens = TurnTokenService(turnDurationMillis = 400, clock = Clock.systemUTC()),
        )
        notifier.connect("alice")
        manager.join("alice", "conn-alice")
        val token = assertNotNull(manager.activeTokenForTest())

        delay(100)
        val released = assertIs<TurnReleaseOutcome.Released>(
            manager.release("alice", "conn-alice", token.value),
        )
        assertEquals(ParticipantState.OBSERVING, released.state.state)

        delay(500)

        assertTrue(notifier.messages("alice", MessageType.TURN_ENDED).isEmpty())
        assertEquals(ParticipantState.OBSERVING, manager.status("alice").state)
    }

    @Test
    fun `si falla turn granted se descarta el piloto`() = runBlocking {
        val manager = newManager()
        notifier.connect("alice")
        notifier.connect("bob")
        notifier.reject("alice")

        val outcome = manager.join("alice", "conn-alice")
        val joined = assertIs<QueueJoinOutcome.Joined>(outcome)
        assertEquals(ParticipantState.OBSERVING, joined.state.state)
        assertNull(manager.activeTokenForTest())

        manager.join("bob", "conn-bob")

        assertEquals(ParticipantState.PILOTING, manager.status("bob").state)
        assertNotNull(notifier.last("bob", MessageType.TURN_GRANTED))
    }

    @Test
    fun `estimacion de espera con y sin piloto`() {
        val now = 1_000_000L
        val duration = 60_000L

        assertEquals(0, TurnManager.estimateWaitSeconds(1, null, now, duration))
        assertEquals(60, TurnManager.estimateWaitSeconds(2, null, now, duration))
        assertEquals(120, TurnManager.estimateWaitSeconds(3, null, now, duration))

        val endsAt = now + 60_000L
        assertEquals(60, TurnManager.estimateWaitSeconds(1, endsAt, now, duration))
        assertEquals(120, TurnManager.estimateWaitSeconds(2, endsAt, now, duration))
        assertEquals(180, TurnManager.estimateWaitSeconds(3, endsAt, now, duration))
    }

    @Test
    fun `estado observando tras salir de la cola`() = runBlocking {
        val manager = newManager()
        notifier.connect("alice")
        manager.join("alice", "conn-alice")

        val status = manager.status("alice")

        assertEquals(ParticipantState.OBSERVING, status.state)
        assertNull(status.queuePosition)
        assertNull(status.estimatedWaitSeconds)
        assertNull(status.sessionSecondsRemaining)
    }

    private fun newManager(
        tokens: TurnTokenService = TurnTokenService(turnDurationSeconds = 60),
        clock: Clock = Clock.systemUTC(),
    ): TurnManager = TurnManager(
        queue = TurnQueue(),
        turnTokens = tokens,
        notifier = notifier,
        clock = clock,
    ).also { managers += it }

    private suspend fun TurnManager.activeTokenForTest() = turnTokensForTest().activeToken()

    private fun TurnManager.turnTokensForTest(): TurnTokenService {
        // El manager no expone el servicio; se obtiene del token de TURN_GRANTED.
        val field = TurnManager::class.java.getDeclaredField("turnTokens")
        field.isAccessible = true
        return field.get(this) as TurnTokenService
    }

    private suspend fun TurnManager.revokeForTest(value: String): Boolean =
        turnTokensForTest().revoke(value)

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
