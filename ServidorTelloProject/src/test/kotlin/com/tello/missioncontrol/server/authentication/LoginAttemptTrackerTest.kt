package com.tello.missioncontrol.server.authentication

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LoginAttemptTrackerTest {

    @Test
    fun `empieza sin fallos`() {
        val tracker = LoginAttemptTracker()

        assertEquals(0, tracker.failedAttempts)
        assertFalse(tracker.isBlocked)
    }

    @Test
    fun `bloquea al tercer fallo`() {
        val tracker = LoginAttemptTracker()

        assertEquals(1, tracker.recordFailure())
        assertFalse(tracker.isBlocked)
        assertEquals(2, tracker.recordFailure())
        assertFalse(tracker.isBlocked)
        assertEquals(3, tracker.recordFailure())
        assertTrue(tracker.isBlocked)
    }

    @Test
    fun `reset limpia el contador`() {
        val tracker = LoginAttemptTracker()
        repeat(3) { tracker.recordFailure() }

        tracker.reset()

        assertEquals(0, tracker.failedAttempts)
        assertFalse(tracker.isBlocked)
    }

    @Test
    fun `el maximo es configurable`() {
        val tracker = LoginAttemptTracker(maxAttempts = 2)

        tracker.recordFailure()
        assertFalse(tracker.isBlocked)
        tracker.recordFailure()
        assertTrue(tracker.isBlocked)
    }

    @Test
    fun `rechaza un maximo no positivo`() {
        assertFailsWith<IllegalArgumentException> {
            LoginAttemptTracker(maxAttempts = 0)
        }
    }
}
