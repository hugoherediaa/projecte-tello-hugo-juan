package com.tello.missioncontrol.client

import com.tello.missioncontrol.client.controls.TurnCountdown
import com.tello.missioncontrol.shared.models.TurnToken
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TurnCountdownTest {

    private var nowEpochMs = 1_000L
    private val countdown = TurnCountdown { nowEpochMs }

    private val token = TurnToken(
        value = "turno-1",
        username = "alice",
        issuedAtEpochMs = 1_000L,
        expiresAtEpochMs = 61_000L,
        sessionSeconds = 60,
    )

    @Test
    fun `al empezar quedan los 60 segundos del turno`() {
        assertEquals(60_000L, countdown.remainingMillis(token))
        assertEquals(60, countdown.remainingSeconds(token))
        assertFalse(countdown.isExpired(token))
        assertEquals("quedan 60 s", countdown.format(token))
    }

    @Test
    fun `la cuenta atras avanza con el reloj inyectado`() {
        nowEpochMs = 31_000L

        assertEquals(30_000L, countdown.remainingMillis(token))
        assertEquals(30, countdown.remainingSeconds(token))
        assertEquals("quedan 30 s", countdown.format(token))
    }

    @Test
    fun `los segundos parciales se redondean hacia arriba`() {
        nowEpochMs = 60_999L

        assertEquals(1L, countdown.remainingMillis(token))
        assertEquals(1, countdown.remainingSeconds(token))
        assertFalse(countdown.isExpired(token))
    }

    @Test
    fun `justo al caducar el turno esta agotado`() {
        nowEpochMs = 61_000L

        assertEquals(0L, countdown.remainingMillis(token))
        assertEquals(0, countdown.remainingSeconds(token))
        assertTrue(countdown.isExpired(token))
        assertEquals("turno caducado", countdown.format(token))
    }

    @Test
    fun `despues de caducar nunca es negativo`() {
        nowEpochMs = 90_000L

        assertEquals(0L, countdown.remainingMillis(token))
        assertTrue(countdown.isExpired(token))
        assertEquals("turno caducado", countdown.format(token))
    }

    @Test
    fun `un desfase de reloj no alarga el turno`() {
        nowEpochMs = 0L

        assertEquals(60_000L, countdown.remainingMillis(token))
        assertEquals(60, countdown.remainingSeconds(token))
    }

    @Test
    fun `sin turno no hay cuenta atras`() {
        assertEquals(0L, countdown.remainingMillis(null))
        assertEquals(0, countdown.remainingSeconds(null))
        assertTrue(countdown.isExpired(null))
        assertEquals("sin turno", countdown.format(null))
    }
}
