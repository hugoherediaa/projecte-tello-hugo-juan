package com.tello.missioncontrol.server.authentication

import com.tello.missioncontrol.server.security.PasswordHasher
import kotlinx.serialization.SerializationException
import java.io.InputStream
import java.util.Base64

/** Error de configuracion del fichero de usuarios. */
class UserRepositoryException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * Usuarios cargados en memoria desde `/users.json`.
 *
 * El repositorio se construye una sola vez al arrancar. El mapa es inmutable,
 * asi que se puede consultar desde varias corrutinas sin sincronizacion.
 */
class UserRepository private constructor(
    private val users: Map<String, UserRecord>,
) {

    val size: Int
        get() = users.size

    fun findByUsername(username: String): UserRecord? = users[username]

    fun all(): List<UserRecord> = users.values.toList()

    companion object {
        const val DEFAULT_RESOURCE = "/users.json"

        /** Carga el recurso del classpath. Falla si no existe o no es valido. */
        fun fromClasspath(resource: String = DEFAULT_RESOURCE): UserRepository {
            val stream = UserRepository::class.java.getResourceAsStream(resource)
                ?: throw UserRepositoryException("No se encontro el recurso $resource.")

            return stream.use { fromStream(it) }
        }

        /** Carga el fichero desde texto. Util para tests. */
        fun fromText(text: String): UserRepository {
            val file = try {
                UsersFileCodec.decode(text)
            } catch (exception: SerializationException) {
                throw UserRepositoryException(
                    "El fichero de usuarios no es JSON valido.",
                    exception,
                )
            }

            return fromUsersFile(file)
        }

        private fun fromStream(stream: InputStream): UserRepository =
            fromText(stream.bufferedReader(Charsets.UTF_8).readText())

        private fun fromUsersFile(file: UsersFile): UserRepository {
            if (file.version != UsersFile.CURRENT_VERSION) {
                throw UserRepositoryException(
                    "Version de usuarios no soportada: ${file.version}. " +
                        "Se esperaba ${UsersFile.CURRENT_VERSION}.",
                )
            }
            if (file.algorithm != PasswordHasher.ALGORITHM) {
                throw UserRepositoryException(
                    "Algoritmo de hash no soportado: ${file.algorithm}. " +
                        "Se esperaba ${PasswordHasher.ALGORITHM}.",
                )
            }

            val users = linkedMapOf<String, UserRecord>()
            file.users.forEach { record ->
                validate(record)
                if (users.put(record.username, record) != null) {
                    throw UserRepositoryException(
                        "Usuario duplicado en users.json: ${record.username}.",
                    )
                }
            }

            return UserRepository(users.toMap())
        }

        private fun validate(record: UserRecord) {
            if (record.username.isBlank()) {
                throw UserRepositoryException(
                    "Hay un usuario sin nombre en users.json.",
                )
            }
            if (record.username != record.username.trim()) {
                throw UserRepositoryException(
                    "El usuario '${record.username}' tiene espacios al principio o al final.",
                )
            }
            if (record.salt.isBlank() || record.passwordHash.isBlank()) {
                throw UserRepositoryException(
                    "El usuario '${record.username}' no tiene salt o hash.",
                )
            }

            val salt = decodeBase64(
                record.salt,
                "salt del usuario '${record.username}'",
            )
            if (salt.size != PasswordHasher.SALT_BYTES) {
                throw UserRepositoryException(
                    "El salt del usuario '${record.username}' no mide " +
                        "${PasswordHasher.SALT_BYTES} bytes.",
                )
            }

            val hash = decodeBase64(
                record.passwordHash,
                "hash del usuario '${record.username}'",
            )
            if (hash.size != PasswordHasher.HASH_BYTES) {
                throw UserRepositoryException(
                    "El hash del usuario '${record.username}' no mide " +
                        "${PasswordHasher.HASH_BYTES} bytes.",
                )
            }
        }

        private fun decodeBase64(value: String, label: String): ByteArray =
            try {
                Base64.getDecoder().decode(value)
            } catch (exception: IllegalArgumentException) {
                throw UserRepositoryException(
                    "El $label no es Base64 valido.",
                    exception,
                )
            }
    }
}
