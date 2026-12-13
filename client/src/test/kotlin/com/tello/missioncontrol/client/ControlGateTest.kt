package com.tello.missioncontrol.client

import com.tello.missioncontrol.client.controls.ControlGate
import com.tello.missioncontrol.client.controls.ControlState
import com.tello.missioncontrol.client.controls.TurnCountdown
import com.tello.missioncontrol.shared.models.ParticipantState
import com.tello.missioncontrol.shared.models.TurnToken
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ControlGateTest {

    private var nowEpochMs = 10_000L
    private val gate = ControlGate(TurnCountdown { nowEpochMs })

    private val token = TurnToken(
        value = "turno-1",
        username = "juan",
        issuedAtEpochMs = 0L,
        expiresAtEpochMs = 60_000L,
        sessionSeconds = 60,
    )

    @Test
    fun `piloto con turno vigente puede volar`() {
        val snapshot = piloting()

        assertEquals(ControlState.ENABLED, gate.state(snapshot))
        assertTrue(gate.isEnabled(snapshot))
        assertNull(ControlState.ENABLED.reason)
    }

    @Test
    fun `sin conexion no se puede volar`() {
        val snapshot = piloting().copy(connected = false)

        assertEquals(ControlState.DISCONNECTED, gate.state(snapshot))
        assertFalse(gate.isEnabled(snapshot))
    }

    @Test
    fun `sin sesion iniciada no se puede volar`() {
        val snapshot = piloting().copy(username = null)

        assertEquals(ControlState.NOT_AUTHENTICATED, gate.state(snapshot))
    }

    @Test
    fun `un usuario sin el turno no puede volar`() {
        val waiting = piloting().copy(
            participantState = ParticipantState.WAITING,
            turnToken = null,
        )
        val observing = piloting().copy(
            participantState = ParticipantState.OBSERVING,
            turnToken = null,
        )

        assertEquals(ControlState.NOT_PILOTING, gate.state(waiting))
        assertEquals(ControlState.NOT_PILOTING, gate.state(observing))
    }

    @Test
    fun `el estado piloting sin token no habilita los controles`() {
        val snapshot = piloting().copy(turnToken = null)

        assertEquals(ControlState.NOT_PILOTING, gate.state(snapshot))
    }

    @Test
    fun `con el turno caducado los controles se bloquean`() {
        nowEpochMs = token.expiresAtEpochMs

        assertEquals(ControlState.TURN_EXPIRED, gate.state(piloting()))
    }

    @Test
    fun `justo antes de caducar los controles siguen activos`() {
        nowEpochMs = token.expiresAtEpochMs - 1

        assertEquals(ControlState.ENABLED, gate.state(piloting()))
    }

    @Test
    fun `todos los bloqueos explican el motivo`() {
        val states = ControlState.entries.filterNot { it.isEnabled }

        assertEquals(4, states.size)
        assertTrue(states.all { !it.reason.isNullOrBlank() })
    }

    private fun piloting() = ClientSnapshot(
        connected = true,
        username = "juan",
        participantState = ParticipantState.PILOTING,
        turnToken = token,
    )
}
