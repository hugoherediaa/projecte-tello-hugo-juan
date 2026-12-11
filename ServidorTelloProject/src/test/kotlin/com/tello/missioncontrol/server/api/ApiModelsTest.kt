package com.tello.missioncontrol.server.api

import com.tello.missioncontrol.server.history.TurnHistoryEntry as DomainTurnHistoryEntry
import com.tello.missioncontrol.server.history.TurnHistoryPage
import com.tello.missioncontrol.server.queue.QueueStateSnapshot
import com.tello.missioncontrol.server.telemetry.TelemetryMode
import com.tello.missioncontrol.server.telemetry.TelemetrySnapshot
import com.tello.missioncontrol.shared.models.QueueEntry
import com.tello.missioncontrol.shared.models.Telemetry
import com.tello.missioncontrol.shared.protocol.TurnEndReason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ApiModelsTest {

    @Test
    fun `queue response serializa piloto nulo y espera`() {
        val response = QueueResponse(
            updatedAtEpochMs = 1_000,
            activePilot = null,
            waiting = listOf(
                WaitingEntry(position = 1, username = "bob", joinedAtEpochMs = 900),
            ),
        )

        val json = ApiJson.encode(response)

        assertTrue(json.contains("\"activePilot\":null"))
        assertTrue(json.contains("\"position\":1"))
        assertTrue(json.contains("\"username\":\"bob\""))
    }

    @Test
    fun `adapter de cola mapea piloto activo y espera`() {
        val snapshot = QueueStateSnapshot(
            entries = listOf(
                QueueEntry(username = "bob", position = 1, joinedAtEpochMs = 2_000),
                QueueEntry(username = "carol", position = 2, joinedAtEpochMs = 3_000),
            ),
            activePilotUsername = "alice",
            activeTurnEndsAtEpochMs = 61_000,
            activeSecondsRemaining = 42,
            updatedAtEpochMs = 19_000,
        )

        val response = snapshot.toResponse()

        assertEquals(19_000, response.updatedAtEpochMs)
        assertEquals("alice", response.activePilot?.username)
        assertEquals(61_000, response.activePilot?.turnEndsAtEpochMs)
        assertEquals(42, response.activePilot?.secondsRemaining)
        assertEquals(listOf(1, 2), response.waiting.map { it.position })
        assertEquals(listOf("bob", "carol"), response.waiting.map { it.username })
    }

    @Test
    fun `adapter de cola sin piloto deja active pilot nulo`() {
        val snapshot = QueueStateSnapshot(
            entries = emptyList(),
            activePilotUsername = null,
            activeTurnEndsAtEpochMs = null,
            activeSecondsRemaining = null,
            updatedAtEpochMs = 5_000,
        )

        val response = snapshot.toResponse()

        assertNull(response.activePilot)
        assertTrue(response.waiting.isEmpty())
    }

    @Test
    fun `adapter de historial traduce motivos y conserva total y limite`() {
        val page = TurnHistoryPage(
            total = 2,
            entries = listOf(
                DomainTurnHistoryEntry(
                    turnId = "id-1",
                    username = "alice",
                    grantedAtEpochMs = 1_000,
                    endedAtEpochMs = 61_000,
                    durationSeconds = 60,
                    endReason = TurnEndReason.EXPIRED,
                    nextPilotUsername = "bob",
                ),
            ),
        )

        val response = page.toResponse(limit = 1)

        assertEquals(1, response.limit)
        assertEquals(2, response.total)
        assertEquals(1, response.entries.size)
        assertEquals(ApiTurnEndReason.EXPIRED, response.entries.single().endReason)
        assertEquals("bob", response.entries.single().nextPilotUsername)
    }

    @Test
    fun `adapter de historial rechaza REPLACED`() {
        val page = TurnHistoryPage(
            total = 1,
            entries = listOf(
                DomainTurnHistoryEntry(
                    turnId = "id-1",
                    username = "alice",
                    grantedAtEpochMs = 1_000,
                    endedAtEpochMs = 2_000,
                    durationSeconds = 1,
                    endReason = TurnEndReason.REPLACED,
                    nextPilotUsername = null,
                ),
            ),
        )

        assertFailsWith<IllegalArgumentException> {
            page.toResponse(limit = 10)
        }
    }

    @Test
    fun `telemetry response serializa muestra ausente como null`() {
        val response = TelemetryResponse(
            available = false,
            droneMode = TelemetryMode.SIMULATOR,
            telemetry = null,
            ageMs = null,
        )

        val json = ApiJson.encode(response)

        assertTrue(json.contains("\"droneMode\":\"SIMULATOR\""))
        assertTrue(json.contains("\"telemetry\":null"))
        assertTrue(json.contains("\"ageMs\":null"))
    }

    @Test
    fun `adapter de telemetria conserva muestra y antiguedad`() {
        val telemetry = Telemetry(
            batteryPercent = 87,
            heightCm = 100,
            temperatureC = 62.0,
            speedCmS = 0.0,
            capturedAtEpochMs = 1_000,
        )
        val snapshot = TelemetrySnapshot(
            available = true,
            droneMode = TelemetryMode.REAL,
            telemetry = telemetry,
            ageMs = 350,
        )

        val response = snapshot.toResponse()

        assertTrue(response.available)
        assertEquals(TelemetryMode.REAL, response.droneMode)
        assertEquals(telemetry, response.telemetry)
        assertEquals(350, response.ageMs)
    }

    @Test
    fun `api error serializa codigo y mensaje`() {
        val json = ApiJson.encode(
            ApiErrorResponse(ApiError(code = "NOT_FOUND", message = "Recurso no encontrado.")),
        )

        assertTrue(json.contains("\"code\":\"NOT_FOUND\""))
        assertTrue(json.contains("\"message\":\"Recurso no encontrado.\""))
    }

    @Test
    fun `encodeUtf8 usa bytes reales y no caracteres`() {
        val response = QueueResponse(
            updatedAtEpochMs = 1_000,
            activePilot = null,
            waiting = listOf(
                WaitingEntry(position = 1, username = "josé🙂", joinedAtEpochMs = 900),
            ),
        )

        val text = ApiJson.encode(response)
        val bytes = ApiJson.encodeUtf8(response)

        assertEquals(text.toByteArray(Charsets.UTF_8).size, bytes.size)
        assertTrue(bytes.size > text.length)
    }
}
