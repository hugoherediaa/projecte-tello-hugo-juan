package com.tello.missioncontrol.client

import com.tello.missioncontrol.client.ui.FlightControlPanel
import com.tello.missioncontrol.shared.models.ErrorCode
import com.tello.missioncontrol.shared.models.FlightCommand
import com.tello.missioncontrol.shared.models.FlightResult
import com.tello.missioncontrol.shared.models.ParticipantState
import com.tello.missioncontrol.shared.models.ServerError
import com.tello.missioncontrol.shared.models.Telemetry
import com.tello.missioncontrol.shared.models.TurnToken
import kotlin.test.Test
import kotlin.test.assertEquals

class FlightControlPanelTest {

    private val panel = FlightControlPanel(now = { 15_000L })

    private val token = TurnToken(
        value = "turno-1",
        username = "juan",
        issuedAtEpochMs = 0L,
        expiresAtEpochMs = 60_000L,
        sessionSeconds = 60,
    )

    @Test
    fun `muestra estado cola turno telemetria y ultima orden`() {
        val snapshot = ClientSnapshot(
            connected = true,
            username = "juan",
            participantState = ParticipantState.PILOTING,
            turnToken = token,
            turnSecondsRemaining = 45,
            telemetry = sample(capturedAtEpochMs = 14_000L),
            lastFlightResult = FlightResult(
                accepted = true,
                command = FlightCommand.UP,
                droneResponse = "ok",
                executedAtEpochMs = 14_500L,
            ),
        )

        assertEquals(
            listOf(
                "=== Control de vuelo ===",
                "Conexion    : conectada (juan)",
                "Estado      : PILOTING",
                "Cola        : pilotando",
                "Turno       : juan, quedan 45 s",
                "Telemetria  : bat=82% altura=120cm temp=61.5C vel=12.0cm/s",
                "Ultima orden: UP aceptada (ok)",
            ).joinToString("\n"),
            panel.render(snapshot),
        )
    }

    @Test
    fun `describe la espera en la cola`() {
        val snapshot = ClientSnapshot(
            connected = true,
            username = "ana",
            participantState = ParticipantState.WAITING,
            queuePosition = 2,
            estimatedWaitSeconds = 120,
        )

        val text = panel.render(snapshot)

        assertEquals("en cola, posicion 2, espera ~120 s", line(text, "Cola"))
        assertEquals("sin turno", line(text, "Turno"))
        assertEquals("sin datos", line(text, "Telemetria"))
    }

    @Test
    fun `sin sesion muestra el cliente desconectado`() {
        val snapshot = ClientSnapshot(participantState = ParticipantState.DISCONNECTED)

        val text = panel.render(snapshot)

        assertEquals("desconectada", line(text, "Conexion"))
        assertEquals("sin conexion", line(text, "Cola"))
        assertEquals(
            listOf(
                "=== Control de vuelo ===",
                "Conexion    : desconectada",
                "Estado      : DISCONNECTED",
                "Cola        : sin conexion",
                "Turno       : sin turno",
                "Telemetria  : sin datos",
            ).joinToString("\n"),
            text,
        )
    }

    @Test
    fun `una orden rechazada muestra el error una sola vez`() {
        val error = ServerError(
            code = ErrorCode.COMMAND_TIMEOUT,
            message = "El dron no respondio a tiempo.",
        )
        val snapshot = ClientSnapshot(
            connected = true,
            participantState = ParticipantState.PILOTING,
            turnToken = token,
            lastFlightResult = FlightResult(
                accepted = false,
                command = FlightCommand.LAND,
                error = error,
                executedAtEpochMs = 14_000L,
            ),
            lastError = error,
        )

        val text = panel.render(snapshot)

        assertEquals(
            "LAND rechazada (COMMAND_TIMEOUT: El dron no respondio a tiempo.)",
            line(text, "Ultima orden"),
        )
        assertEquals(0, text.lines().count { it.startsWith("Error") })
    }

    @Test
    fun `un error de sesion se muestra aparte del ultimo vuelo`() {
        val snapshot = ClientSnapshot(
            connected = true,
            participantState = ParticipantState.OBSERVING,
            lastFlightResult = FlightResult(
                accepted = true,
                command = FlightCommand.TAKEOFF,
                droneResponse = "ok",
                executedAtEpochMs = 14_000L,
            ),
            lastError = ServerError(
                code = ErrorCode.NOT_YOUR_TURN,
                message = "Solo el piloto activo puede enviar ordenes.",
            ),
        )

        val text = panel.render(snapshot)

        assertEquals("TAKEOFF aceptada (ok)", line(text, "Ultima orden"))
        assertEquals(
            "NOT_YOUR_TURN: Solo el piloto activo puede enviar ordenes.",
            line(text, "Error"),
        )
    }

    @Test
    fun `avisa de telemetria obsoleta`() {
        val snapshot = ClientSnapshot(
            connected = true,
            participantState = ParticipantState.PILOTING,
            turnToken = token,
            telemetry = sample(capturedAtEpochMs = 5_000L),
        )

        assertEquals(
            "bat=82% altura=120cm temp=61.5C vel=12.0cm/s (obsoleta, 10 s)",
            line(panel.render(snapshot), "Telemetria"),
        )
    }

    private fun line(text: String, label: String): String =
        text.lines().first { it.startsWith(label) }.substringAfter(':').trim()

    private fun sample(capturedAtEpochMs: Long) = Telemetry(
        batteryPercent = 82,
        heightCm = 120,
        temperatureC = 61.5,
        speedCmS = 12.0,
        capturedAtEpochMs = capturedAtEpochMs,
    )
}
