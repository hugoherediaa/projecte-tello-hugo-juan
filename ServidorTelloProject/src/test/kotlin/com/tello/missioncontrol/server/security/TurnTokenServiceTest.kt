package com.tello.missioncontrol.server.security

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TurnTokenServiceTest {

    private val start = Instant.parse("2026-01-01T00:00:00Z")
    private val clock = MutableClock(start)
    private val service = TurnTokenService(turnDurationSeconds = 60, clock = clock)

    @Test
    fun `emite y valida un token`() = runBlocking {
        val token = service.issue("alice", "conn-1")

        assertEquals("alice", token.username)
        assertEquals(start.toEpochMilli(), token.issuedAtEpochMs)
        assertEquals(start.toEpochMilli() + 60_000, token.expiresAtEpochMs)
        assertEquals(60, token.sessionSeconds)
        assertTrue(token.value.isNotBlank())

        val validation = service.validate(token.value, "alice", "conn-1")

        val valid = assertIs<TurnTokenValidation.Valid>(validation)
        assertEquals(token, valid.token)
    }

    @Test
    fun `el ttl configurable se refleja en el token`() = runBlocking {
        val shortLived = TurnTokenService(turnDurationSeconds = 90, clock = clock)

        val token = shortLived.issue("alice", "conn-1")

        assertEquals(90, token.sessionSeconds)
        assertEquals(start.toEpochMilli() + 90_000, token.expiresAtEpochMs)
    }

    @Test
    fun `token ausente`() = runBlocking {
        assertEquals(
            TurnTokenValidation.Missing,
            service.validate(null, "alice", "conn-1"),
        )
        assertEquals(
            TurnTokenValidation.Missing,
            service.validate("", "alice", "conn-1"),
        )
        assertEquals(
            TurnTokenValidation.Missing,
            service.validate("   ", "alice", "conn-1"),
        )
    }

    @Test
    fun `token desconocido`() = runBlocking {
        service.issue("alice", "conn-1")

        assertEquals(
            TurnTokenValidation.Unknown,
            service.validate("no-existe", "alice", "conn-1"),
        )
    }

    @Test
    fun `token de otro usuario`() = runBlocking {
        val token = service.issue("alice", "conn-1")

        assertEquals(
            TurnTokenValidation.WrongUser,
            service.validate(token.value, "bob", "conn-1"),
        )
    }

    @Test
    fun `token de otra conexion`() = runBlocking {
        val token = service.issue("alice", "conn-1")

        assertEquals(
            TurnTokenValidation.WrongConnection,
            service.validate(token.value, "alice", "conn-2"),
        )
    }

    @Test
    fun `token caducado`() = runBlocking {
        val token = service.issue("alice", "conn-1")

        clock.instant = start.plusSeconds(60)

        assertEquals(
            TurnTokenValidation.Expired,
            service.validate(token.value, "alice", "conn-1"),
        )
    }

    @Test
    fun `token valido justo antes de caducar`() = runBlocking {
        val token = service.issue("alice", "conn-1")

        clock.instant = start.plusSeconds(59)

        assertIs<TurnTokenValidation.Valid>(
            service.validate(token.value, "alice", "conn-1"),
        )
    }

    @Test
    fun `token caducado con ttl corto y espera real`() = runBlocking {
        val shortLived = TurnTokenService(turnDurationSeconds = 1)
        val token = shortLived.issue("alice", "conn-1")

        delay(1_100)

        assertEquals(
            TurnTokenValidation.Expired,
            shortLived.validate(token.value, "alice", "conn-1"),
        )
    }

    @Test
    fun `token revocado`() = runBlocking {
        val token = service.issue("alice", "conn-1")

        assertTrue(service.revoke(token.value))
        assertEquals(
            TurnTokenValidation.Unknown,
            service.validate(token.value, "alice", "conn-1"),
        )
        assertFalse(service.revoke(token.value))
        assertNull(service.activeToken())
    }

    @Test
    fun `revocar otro token no invalida el activo`() = runBlocking {
        val token = service.issue("alice", "conn-1")

        assertFalse(service.revoke("no-existe"))
        assertIs<TurnTokenValidation.Valid>(
            service.validate(token.value, "alice", "conn-1"),
        )
    }

    @Test
    fun `emitir uno nuevo invalida el anterior`() = runBlocking {
        val first = service.issue("alice", "conn-1")
        val second = service.issue("alice", "conn-2")

        assertNotEquals(first.value, second.value)
        assertEquals(
            TurnTokenValidation.Unknown,
            service.validate(first.value, "alice", "conn-1"),
        )
        assertIs<TurnTokenValidation.Valid>(
            service.validate(second.value, "alice", "conn-2"),
        )
        assertEquals(second, service.activeToken())
    }

    @Test
    fun `solo hay un token de turno activo`() = runBlocking {
        val aliceToken = service.issue("alice", "conn-1")
        service.issue("bob", "conn-2")

        assertEquals(
            TurnTokenValidation.Unknown,
            service.validate(aliceToken.value, "alice", "conn-1"),
        )
    }

    @Test
    fun `revokeActive descarta el token`() = runBlocking {
        val token = service.issue("alice", "conn-1")

        service.revokeActive()

        assertNull(service.activeToken())
        assertEquals(
            TurnTokenValidation.Unknown,
            service.validate(token.value, "alice", "conn-1"),
        )
    }

    @Test
    fun `rechaza username o conexion vacios`() = runBlocking {
        assertFailsWith<IllegalArgumentException> {
            service.issue("", "conn-1")
        }
        assertFailsWith<IllegalArgumentException> {
            service.issue("alice", " ")
        }
    }

    @Test
    fun `rechaza un ttl no positivo`() {
        assertFailsWith<IllegalArgumentException> {
            TurnTokenService(turnDurationSeconds = 0, clock = clock)
        }
        assertFailsWith<IllegalArgumentException> {
            TurnTokenService(turnDurationSeconds = -1, clock = clock)
        }
    }

    private class MutableClock(
        var instant: Instant,
    ) : Clock() {

        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = instant
    }
}
