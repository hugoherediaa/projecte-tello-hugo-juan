package com.tello.missioncontrol.server.security

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** Salt y hash de una contrasena, ambos codificados en Base64. */
data class PasswordHash(
    val salt: String,
    val hash: String,
)

/**
 * Hash de contrasenas con SHA-256 y salt individual.
 *
 * El salt se genera con [SecureRandom] para cada contrasena y se guarda junto
 * al hash. La verificacion usa [MessageDigest.isEqual] para comparar en tiempo
 * constante y no filtrar informacion por el tiempo de respuesta.
 *
 * El formato es deliberadamente simple (SHA-256 + salt) porque asi lo exige el
 * enunciado del proyecto. En un sistema real se usaria un KDF con iteraciones
 * (PBKDF2, bcrypt o Argon2).
 */
class PasswordHasher(
    private val secureRandom: SecureRandom = SecureRandom(),
) {

    /** Genera un salt nuevo y devuelve el hash de [password]. */
    fun hash(password: String): PasswordHash {
        val saltBytes = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
        val hashBytes = digest(saltBytes, password)

        return PasswordHash(
            salt = Base64.getEncoder().encodeToString(saltBytes),
            hash = Base64.getEncoder().encodeToString(hashBytes),
        )
    }

    /** Comprueba [password] contra un salt y un hash guardados. */
    fun verify(password: String, salt: String, hash: String): Boolean {
        val saltBytes = decodeOrNull(salt) ?: return false
        val expected = decodeOrNull(hash) ?: return false
        val actual = digest(saltBytes, password)

        return MessageDigest.isEqual(expected, actual)
    }

    /** Comprueba [password] contra un [PasswordHash] guardado. */
    fun verify(password: String, stored: PasswordHash): Boolean =
        verify(password, stored.salt, stored.hash)

    private fun digest(salt: ByteArray, password: String): ByteArray =
        MessageDigest.getInstance(ALGORITHM).run {
            update(salt)
            update(password.toByteArray(Charsets.UTF_8))
            digest()
        }

    private fun decodeOrNull(value: String): ByteArray? =
        try {
            Base64.getDecoder().decode(value)
        } catch (exception: IllegalArgumentException) {
            null
        }

    companion object {
        const val ALGORITHM = "SHA-256"
        const val SALT_BYTES = 16
        const val HASH_BYTES = 32
    }
}
