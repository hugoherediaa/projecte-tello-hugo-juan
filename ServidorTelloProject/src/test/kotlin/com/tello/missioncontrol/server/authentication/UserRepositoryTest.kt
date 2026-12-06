package com.tello.missioncontrol.server.authentication

import com.tello.missioncontrol.server.security.PasswordHasher
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UserRepositoryTest {

    private val hasher = PasswordHasher()

    private fun validRecord(username: String): UserRecord =
        UserFactory.create(username, "secreto", hasher)

    @Test
    fun `carga el usuario demo desde el recurso`() {
        val repository = UserRepository.fromClasspath()

        val demo = assertNotNull(repository.findByUsername("demo"))

        assertTrue(hasher.verify("demo", demo.salt, demo.passwordHash))
    }

    @Test
    fun `carga un fichero valido desde texto`() {
        val record = validRecord("hugo")
        val text = UsersFileCodec.encode(UsersFile(users = listOf(record)))

        val repository = UserRepository.fromText(text)

        assertEquals(record, repository.findByUsername("hugo"))
        assertEquals(1, repository.size)
    }

    @Test
    fun `devuelve null para un usuario desconocido`() {
        val text = UsersFileCodec.encode(
            UsersFile(users = listOf(validRecord("hugo"))),
        )

        assertNull(UserRepository.fromText(text).findByUsername("juan"))
    }

    @Test
    fun `acepta un fichero sin usuarios`() {
        val repository = UserRepository.fromText(UsersFileCodec.encode(UsersFile()))

        assertEquals(0, repository.size)
    }

    @Test
    fun `falla si el recurso no existe`() {
        assertFailsWith<UserRepositoryException> {
            UserRepository.fromClasspath("/no-existe.json")
        }
    }

    @Test
    fun `falla con json invalido`() {
        assertFailsWith<UserRepositoryException> {
            UserRepository.fromText("{no es json}")
        }
    }

    @Test
    fun `falla con version incorrecta`() {
        val text = UsersFileCodec.encode(
            UsersFile(version = 2, users = listOf(validRecord("hugo"))),
        )

        assertFailsWith<UserRepositoryException> {
            UserRepository.fromText(text)
        }
    }

    @Test
    fun `falla con algoritmo incorrecto`() {
        val text = UsersFileCodec.encode(
            UsersFile(algorithm = "MD5", users = listOf(validRecord("hugo"))),
        )

        assertFailsWith<UserRepositoryException> {
            UserRepository.fromText(text)
        }
    }

    @Test
    fun `falla con usuarios duplicados`() {
        val record = validRecord("hugo")
        val text = UsersFileCodec.encode(UsersFile(users = listOf(record, record)))

        assertFailsWith<UserRepositoryException> {
            UserRepository.fromText(text)
        }
    }

    @Test
    fun `falla con campos vacios`() {
        val text = UsersFileCodec.encode(
            UsersFile(users = listOf(UserRecord("", "", ""))),
        )

        assertFailsWith<UserRepositoryException> {
            UserRepository.fromText(text)
        }
    }

    @Test
    fun `falla con username sin recortar`() {
        val record = validRecord("hugo").copy(username = " hugo ")
        val text = UsersFileCodec.encode(UsersFile(users = listOf(record)))

        assertFailsWith<UserRepositoryException> {
            UserRepository.fromText(text)
        }
    }

    @Test
    fun `falla con salt o hash invalidos`() {
        val record = validRecord("hugo")
        val badSalt = UsersFileCodec.encode(
            UsersFile(users = listOf(record.copy(salt = "no-es-base64"))),
        )
        val badHash = UsersFileCodec.encode(
            UsersFile(users = listOf(record.copy(passwordHash = "no-es-base64"))),
        )

        assertFailsWith<UserRepositoryException> {
            UserRepository.fromText(badSalt)
        }
        assertFailsWith<UserRepositoryException> {
            UserRepository.fromText(badHash)
        }
    }
}
