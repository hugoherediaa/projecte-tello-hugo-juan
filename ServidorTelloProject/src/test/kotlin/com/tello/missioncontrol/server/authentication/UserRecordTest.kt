package com.tello.missioncontrol.server.authentication

import com.tello.missioncontrol.server.security.PasswordHasher
import kotlinx.serialization.SerializationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UserRecordTest {

    private fun record(
        username: String,
        salt: String = "salt",
        hash: String = "hash",
    ) = UserRecord(username = username, salt = salt, passwordHash = hash)

    @Test
    fun `serializa el esquema esperado`() {
        val file = UsersFile(users = listOf(record("demo")))

        val json = UsersFileCodec.encode(file)

        assertTrue(json.contains("\"version\": 1"))
        assertTrue(json.contains("\"algorithm\": \"SHA-256\""))
        assertTrue(json.contains("\"username\": \"demo\""))
        assertTrue(json.contains("\"salt\": \"salt\""))
        assertTrue(json.contains("\"passwordHash\": \"hash\""))
    }

    @Test
    fun `hace round trip del fichero`() {
        val file = UsersFile(
            users = listOf(record("demo"), record("juan")),
        )

        val decoded = UsersFileCodec.decode(UsersFileCodec.encode(file))

        assertEquals(file, decoded)
    }

    @Test
    fun `rechaza json invalido`() {
        assertFailsWith<SerializationException> {
            UsersFileCodec.decode("{no es json}")
        }
    }

    @Test
    fun `anade un usuario nuevo al final`() {
        val file = UsersFile(users = listOf(record("a"), record("b")))

        val updated = file.withUser(record("c"))

        assertEquals(listOf("a", "b", "c"), updated.users.map { it.username })
    }

    @Test
    fun `reemplaza un usuario existente sin cambiar el orden`() {
        val file = UsersFile(
            users = listOf(record("a"), record("b", salt = "viejo")),
        )

        val updated = file.withUser(record("b", salt = "nuevo"))

        assertEquals(listOf("a", "b"), updated.users.map { it.username })
        assertEquals("nuevo", updated.find("b")?.salt)
    }

    @Test
    fun `la entrada generada verifica la contrasena`() {
        val hasher = PasswordHasher()

        val record = UserFactory.create("demo", "demo", hasher)

        assertEquals("demo", record.username)
        assertTrue(hasher.verify("demo", record.salt, record.passwordHash))
        assertFalse(hasher.verify("otra", record.salt, record.passwordHash))
    }

    @Test
    fun `la entrada impresa no contiene la contrasena`() {
        val record = UserFactory.create("demo", "demo-secreta")

        val entry = UsersFileCodec.encodeRecord(record)

        assertFalse(entry.contains("demo-secreta"))
        assertTrue(entry.contains("\"username\": \"demo\""))
    }
}
