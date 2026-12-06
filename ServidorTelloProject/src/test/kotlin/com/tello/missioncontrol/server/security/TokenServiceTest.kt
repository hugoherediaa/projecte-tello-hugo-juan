package com.tello.missioncontrol.server.security

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TokenServiceTest {

    private val start = Instant.parse("2026-01-01T00:00:00Z")
    private val clock = MutableClock(start)
    private val service = TokenService(ttlSeconds = 60, clock = clock)

    @Test
    fun `emite y valida un token`() {
        val issued = service.issueSessionToken("hugo", "conn-1")

        assertEquals("hugo", issued.token.username)
        assertEquals(start.toEpochMilli(), issued.token.issuedAtEpochMs)
        assertEquals(start.toEpochMilli() + 60_000, issued.token.expiresAtEpochMs)
        assertTrue(issued.token.value.isNotBlank())
        assertNull(issued.replacedConnectionId)

        val validation = service.validate(issued.token.value, "conn-1")

        val valid = assertIs<TokenValidation.Valid>(validation)
        assertEquals(issued.token, valid.token)
    }

    @Test
    fun `token ausente`() {
        assertEquals(TokenValidation.Missing, service.validate(null, "conn-1"))
        assertEquals(TokenValidation.Missing, service.validate("", "conn-1"))
        assertEquals(TokenValidation.Missing, service.validate("   ", "conn-1"))
    }

    @Test
    fun `token desconocido`() {
        assertEquals(
            TokenValidation.Unknown,
            service.validate("no-existe", "conn-1"),
        )
    }

    @Test
    fun `token de otra conexion`() {
        val issued = service.issueSessionToken("hugo", "conn-1")

        assertEquals(
            TokenValidation.WrongConnection,
            service.validate(issued.token.value, "conn-2"),
        )
    }

    @Test
    fun `token caducado`() {
        val issued = service.issueSessionToken("hugo", "conn-1")

        clock.instant = start.plusSeconds(60)

        assertEquals(
            TokenValidation.Expired,
            service.validate(issued.token.value, "conn-1"),
        )
    }

    @Test
    fun `token valido justo antes de caducar`() {
        val issued = service.issueSessionToken("hugo", "conn-1")

        clock.instant = start.plusSeconds(59)

        assertIs<TokenValidation.Valid>(
            service.validate(issued.token.value, "conn-1"),
        )
    }

    @Test
    fun `revoca por token`() {
        val issued = service.issueSessionToken("hugo", "conn-1")

        assertTrue(service.revoke(issued.token.value))
        assertEquals(
            TokenValidation.Unknown,
            service.validate(issued.token.value, "conn-1"),
        )
        assertFalse(service.revoke(issued.token.value))
    }

    @Test
    fun `revoca por conexion`() {
        val issued = service.issueSessionToken("hugo", "conn-1")

        assertEquals(issued.token, service.revokeByConnection("conn-1"))
        assertEquals(
            TokenValidation.Unknown,
            service.validate(issued.token.value, "conn-1"),
        )
    }

    @Test
    fun `revoca por usuario`() {
        val issued = service.issueSessionToken("hugo", "conn-1")

        assertEquals("conn-1", service.revokeByUsername("hugo"))
        assertEquals(
            TokenValidation.Unknown,
            service.validate(issued.token.value, "conn-1"),
        )
    }

    @Test
    fun `revocar algo desconocido devuelve null o false`() {
        assertNull(service.revokeByConnection("conn-x"))
        assertNull(service.revokeByUsername("nadie"))
        assertFalse(service.revoke("no-existe"))
    }

    @Test
    fun `un login nuevo reemplaza la sesion anterior`() {
        val first = service.issueSessionToken("hugo", "conn-1")
        val second = service.issueSessionToken("hugo", "conn-2")

        assertEquals("conn-1", second.replacedConnectionId)
        assertNotEquals(first.token.value, second.token.value)
        assertEquals(
            TokenValidation.Unknown,
            service.validate(first.token.value, "conn-1"),
        )
        assertIs<TokenValidation.Valid>(
            service.validate(second.token.value, "conn-2"),
        )
    }

    @Test
    fun `una conexion no puede tener dos sesiones`() {
        val first = service.issueSessionToken("hugo", "conn-1")
        val second = service.issueSessionToken("juan", "conn-1")

        assertNull(second.replacedConnectionId)
        assertEquals(
            TokenValidation.Unknown,
            service.validate(first.token.value, "conn-1"),
        )
        assertIs<TokenValidation.Valid>(
            service.validate(second.token.value, "conn-1"),
        )
    }

    @Test
    fun `rechaza username o conexion vacios`() {
        assertFailsWith<IllegalArgumentException> {
            service.issueSessionToken("", "conn-1")
        }
        assertFailsWith<IllegalArgumentException> {
            service.issueSessionToken("hugo", " ")
        }
    }

    @Test
    fun `activeCount no cuenta los caducados`() {
        service.issueSessionToken("hugo", "conn-1")
        assertEquals(1, service.activeCount)

        clock.instant = start.plusSeconds(60)
        assertEquals(0, service.activeCount)
    }

    private class MutableClock(
        var instant: Instant,
    ) : Clock() {

        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = instant
    }
}
