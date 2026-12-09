package com.tello.missioncontrol.server.security

import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PasswordHasherTest {

    private val hasher = PasswordHasher()

    @Test
    fun `el salt y el hash tienen el tamano esperado`() {
        val stored = hasher.hash("secreto")

        assertEquals(
            PasswordHasher.SALT_BYTES,
            Base64.getDecoder().decode(stored.salt).size,
        )
        assertEquals(
            PasswordHasher.HASH_BYTES,
            Base64.getDecoder().decode(stored.hash).size,
        )
    }

    @Test
    fun `dos hashes de la misma contrasena usan salts distintos`() {
        val first = hasher.hash("secreto")
        val second = hasher.hash("secreto")

        assertNotEquals(first.salt, second.salt)
        assertNotEquals(first.hash, second.hash)
    }

    @Test
    fun `verifica la contrasena correcta`() {
        val stored = hasher.hash("secreto")

        assertTrue(hasher.verify("secreto", stored))
    }

    @Test
    fun `rechaza una contrasena incorrecta`() {
        val stored = hasher.hash("secreto")

        assertFalse(hasher.verify("otra", stored))
    }

    @Test
    fun `acepta contrasena vacia`() {
        val stored = hasher.hash("")

        assertTrue(hasher.verify("", stored))
        assertFalse(hasher.verify("x", stored))
    }

    @Test
    fun `rechaza salt o hash con base64 invalido`() {
        val stored = hasher.hash("secreto")

        assertFalse(hasher.verify("secreto", "!!!", stored.hash))
        assertFalse(hasher.verify("secreto", stored.salt, "!!!"))
    }

    @Test
    fun `coincide con el vector conocido de sha256 sin salt`() {
        // SHA-256("abc") en Base64.
        val known = "ungWv48Bz+pBQUDeXa4iI7ADYaOWF3qctBD/YfIAFa0="

        assertTrue(hasher.verify("abc", salt = "", hash = known))
        assertFalse(hasher.verify("abd", salt = "", hash = known))
    }
}
