package com.tello.missioncontrol.server.authentication

import com.tello.missioncontrol.server.security.PasswordHasher
import com.tello.missioncontrol.server.security.TokenService
import com.tello.missioncontrol.server.security.TokenValidation
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class AuthServiceTest {

    private val hasher = PasswordHasher()
    private val tokenService = TokenService(ttlSeconds = 60, clock = FixedClock)
    private val repository = UserRepository.fromText(
        UsersFileCodec.encode(
            UsersFile(
                users = listOf(
                    UserFactory.create("hugo", "secreto", hasher),
                ),
            ),
        ),
    )
    private val service = AuthService(repository, hasher, tokenService)

    @Test
    fun `credenciales validas devuelven token`() {
        val outcome = service.authenticate("hugo", "secreto", "conn-1")

        val success = assertIs<AuthOutcome.Success>(outcome)
        assertEquals("hugo", success.result.username)
        assertEquals("hugo", success.result.sessionToken.username)
        assertNull(success.replacedConnectionId)
        assertIs<TokenValidation.Valid>(
            tokenService.validate(success.result.sessionToken.value, "conn-1"),
        )
    }

    @Test
    fun `contrasena incorrecta`() {
        assertEquals(
            AuthOutcome.InvalidCredentials,
            service.authenticate("hugo", "otra", "conn-1"),
        )
    }

    @Test
    fun `usuario desconocido`() {
        assertEquals(
            AuthOutcome.InvalidCredentials,
            service.authenticate("nadie", "secreto", "conn-1"),
        )
    }

    @Test
    fun `el username se recorta`() {
        val outcome = service.authenticate("  hugo  ", "secreto", "conn-1")

        val success = assertIs<AuthOutcome.Success>(outcome)
        assertEquals("hugo", success.result.username)
    }

    @Test
    fun `el username distingue mayusculas`() {
        assertEquals(
            AuthOutcome.InvalidCredentials,
            service.authenticate("Hugo", "secreto", "conn-1"),
        )
    }

    @Test
    fun `la contrasena no se recorta`() {
        assertEquals(
            AuthOutcome.InvalidCredentials,
            service.authenticate("hugo", " secreto ", "conn-1"),
        )
    }

    @Test
    fun `username o contrasena vacios`() {
        assertEquals(
            AuthOutcome.InvalidCredentials,
            service.authenticate("", "secreto", "conn-1"),
        )
        assertEquals(
            AuthOutcome.InvalidCredentials,
            service.authenticate("hugo", "", "conn-1"),
        )
    }

    @Test
    fun `login duplicado devuelve la conexion anterior`() {
        val first = assertIs<AuthOutcome.Success>(
            service.authenticate("hugo", "secreto", "conn-1"),
        )
        val second = assertIs<AuthOutcome.Success>(
            service.authenticate("hugo", "secreto", "conn-2"),
        )

        assertEquals("conn-1", second.replacedConnectionId)
        assertEquals(
            TokenValidation.Unknown,
            tokenService.validate(first.result.sessionToken.value, "conn-1"),
        )
        assertIs<TokenValidation.Valid>(
            tokenService.validate(second.result.sessionToken.value, "conn-2"),
        )
    }

    private object FixedClock : Clock() {

        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = Instant.parse("2026-01-01T00:00:00Z")
    }
}
