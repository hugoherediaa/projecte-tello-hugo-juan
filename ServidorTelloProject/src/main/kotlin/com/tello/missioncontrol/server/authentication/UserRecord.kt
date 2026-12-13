package com.tello.missioncontrol.server.authentication

import com.tello.missioncontrol.server.security.PasswordHasher
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** Usuario tal y como se guarda en users.json. */
@Serializable
data class UserRecord(
    val username: String,
    val salt: String,
    val passwordHash: String,
)

/** Contenido completo del fichero de usuarios. */
@Serializable
data class UsersFile(
    val version: Int = CURRENT_VERSION,
    val algorithm: String = PasswordHasher.ALGORITHM,
    val users: List<UserRecord> = emptyList(),
) {

    fun find(username: String): UserRecord? =
        users.firstOrNull { it.username == username }

    /** Anade [record] o reemplaza el usuario existente conservando el orden. */
    fun withUser(record: UserRecord): UsersFile {
        val index = users.indexOfFirst { it.username == record.username }
        val updated = if (index >= 0) {
            users.toMutableList().also { it[index] = record }
        } else {
            users + record
        }

        return copy(users = updated)
    }

    companion object {
        const val CURRENT_VERSION = 1
    }
}

/** Serializacion del fichero de usuarios y de una entrada suelta. */
@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
object UsersFileCodec {

    private val json = Json {
        prettyPrint = true
        prettyPrintIndent = "  "
        encodeDefaults = true
        ignoreUnknownKeys = false
    }

    fun encode(file: UsersFile): String =
        json.encodeToString(UsersFile.serializer(), file)

    fun decode(text: String): UsersFile =
        json.decodeFromString(UsersFile.serializer(), text)

    fun encodeRecord(record: UserRecord): String =
        json.encodeToString(UserRecord.serializer(), record)
}

/** Fabrica una entrada de usuario a partir de una contrasena en claro. */
object UserFactory {

    fun create(
        username: String,
        password: String,
        hasher: PasswordHasher = PasswordHasher(),
    ): UserRecord {
        val hash = hasher.hash(password)

        return UserRecord(
            username = username,
            salt = hash.salt,
            passwordHash = hash.hash,
        )
    }
}
