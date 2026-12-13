package com.tello.missioncontrol.server.api

import com.tello.missioncontrol.server.history.TurnHistoryStore
import com.tello.missioncontrol.server.queue.TurnManager
import com.tello.missioncontrol.server.queue.TurnNotifier
import com.tello.missioncontrol.server.queue.TurnQueue
import com.tello.missioncontrol.server.security.TurnTokenService
import com.tello.missioncontrol.server.telemetry.TelemetryMode
import com.tello.missioncontrol.server.telemetry.TelemetryService
import com.tello.missioncontrol.shared.models.Telemetry
import com.tello.missioncontrol.shared.protocol.ProtocolMessage
import com.tello.missioncontrol.shared.protocol.TurnEndReason
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ApiAdaptersTest {

    @Test
    fun `proveedor de cola delega en el gestor de turnos`() {
        runBlocking {
            val manager = TurnManager(
                queue = TurnQueue(),
                turnTokens = TurnTokenService(turnDurationSeconds = 60),
                notifier = EmptyNotifier(),
            )

            try {
                val snapshot = manager.asQueueProvider().snapshot()

                assertNull(snapshot.activePilotUsername)
                assertNull(snapshot.activeTurnEndsAtEpochMs)
                assertTrue(snapshot.entries.isEmpty())
            } finally {
                manager.close()
            }
        }
    }

    @Test
    fun `proveedor de historial delega en el store`() {
        runBlocking {
            val store = TurnHistoryStore(maxEntries = 10)

            try {
                val turnId = store.start("alice", 1_000, 61_000)
                store.end(turnId, 61_000, TurnEndReason.RELEASED, nextPilotUsername = null)

                val page = store.asHistoryProvider().recent(limit = 10)

                assertEquals(1, page.total)
                assertEquals("alice", page.entries.single().username)
            } finally {
                store.close()
            }
        }
    }

    @Test
    fun `proveedor de telemetria delega en el servicio`() {
        val sample = Telemetry(
            batteryPercent = 87,
            heightCm = 100,
            temperatureC = 62.0,
            speedCmS = 0.0,
            capturedAtEpochMs = 1_000,
        )
        val service = TelemetryService(
            telemetry = MutableStateFlow(sample),
            mode = MutableStateFlow(TelemetryMode.SIMULATOR),
            maxAgeMs = 5_000,
            clock = Clock.fixed(Instant.ofEpochMilli(2_000), ZoneOffset.UTC),
        )

        val snapshot = service.asTelemetryProvider().snapshot()

        assertTrue(snapshot.available)
        assertEquals(TelemetryMode.SIMULATOR, snapshot.droneMode)
        assertEquals(sample, snapshot.telemetry)
        assertEquals(1_000L, snapshot.ageMs)
    }

    private class EmptyNotifier : TurnNotifier {

        override suspend fun onlineUsernames(): Set<String> = emptySet()

        override suspend fun connectionIdOf(username: String): String? = null

        override suspend fun send(username: String, message: ProtocolMessage): Boolean = false
    }
}
