package com.tello.missioncontrol.server.security

import com.tello.missioncontrol.shared.models.SessionToken
import java.time.Clock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Resultado de emitir una sesion. */
data class IssuedSession(
    val token: SessionToken,
    /** Conexion anterior del mismo usuario, si habia una y es distinta. */
    val replacedConnectionId: String? = null,
)

/** Resultado de validar un token de sesion. */
sealed interface TokenValidation {

    data class Valid(val token: SessionToken) : TokenValidation

    data object Missing : TokenValidation

    data object Expired : TokenValidation

    data object Unknown : TokenValidation

    data object WrongConnection : TokenValidation
}

/**
 * Gestion de tokens de sesion en memoria.
 *
 * Cada token es un UUID ligado a una conexion y a un usuario. Solo puede haber
 * una sesion activa por usuario: emitir una nueva revoca la anterior y devuelve
 * su conexion para que el servidor pueda cerrarla.
 *
 * El [Clock] es inyectable para poder probar la caducidad sin esperar.
 */
class TokenService(
    private val ttlSeconds: Long = DEFAULT_TTL_SECONDS,
    private val clock: Clock = Clock.systemUTC(),
) {

    private val lock = Any()
    private val tokensByValue = ConcurrentHashMap<String, StoredSession>()
    private val tokenByConnection = ConcurrentHashMap<String, String>()
    private val tokenByUsername = ConcurrentHashMap<String, String>()

    init {
        require(ttlSeconds > 0) { "El TTL del token debe ser positivo." }
    }

    /** Numero de sesiones no caducadas. */
    val activeCount: Int
        get() = synchronized(lock) {
            val now = clock.millis()
            tokensByValue.values.count { it.token.expiresAtEpochMs > now }
        }

    /**
     * Emite un token para [username] en [connectionId].
     *
     * Si el usuario ya tenia sesion, se revoca. Si la conexion ya tenia una
     * sesion de otro usuario, tambien se revoca.
     */
    fun issueSessionToken(username: String, connectionId: String): IssuedSession {
        require(username.isNotBlank()) { "El username no puede estar vacio." }
        require(connectionId.isNotBlank()) { "El connectionId no puede estar vacio." }

        return synchronized(lock) {
            val replaced = tokenByUsername.remove(username)?.let { oldValue ->
                val old = tokensByValue.remove(oldValue)
                if (old != null && tokenByConnection[old.connectionId] == oldValue) {
                    tokenByConnection.remove(old.connectionId)
                }
                old
            }

            tokenByConnection.remove(connectionId)?.let { oldValue ->
                val old = tokensByValue.remove(oldValue)
                if (old != null && tokenByUsername[old.token.username] == oldValue) {
                    tokenByUsername.remove(old.token.username)
                }
            }

            val issuedAt = clock.millis()
            val token = SessionToken(
                value = UUID.randomUUID().toString(),
                username = username,
                issuedAtEpochMs = issuedAt,
                expiresAtEpochMs = issuedAt + ttlSeconds * 1000L,
            )

            tokensByValue[token.value] = StoredSession(
                token = token,
                connectionId = connectionId,
            )
            tokenByConnection[connectionId] = token.value
            tokenByUsername[username] = token.value

            IssuedSession(
                token = token,
                replacedConnectionId = replaced?.connectionId
                    ?.takeIf { it != connectionId },
            )
        }
    }

    /** Valida [value] para [connectionId]. */
    fun validate(value: String?, connectionId: String): TokenValidation =
        synchronized(lock) {
            if (value.isNullOrBlank()) {
                return@synchronized TokenValidation.Missing
            }

            val stored = tokensByValue[value]
                ?: return@synchronized TokenValidation.Unknown

            if (stored.connectionId != connectionId) {
                return@synchronized TokenValidation.WrongConnection
            }
            if (clock.millis() >= stored.token.expiresAtEpochMs) {
                return@synchronized TokenValidation.Expired
            }

            TokenValidation.Valid(stored.token)
        }

    /** Revoca un token concreto. Devuelve true si existia. */
    fun revoke(value: String): Boolean =
        synchronized(lock) {
            val stored = tokensByValue.remove(value) ?: return@synchronized false

            if (tokenByConnection[stored.connectionId] == value) {
                tokenByConnection.remove(stored.connectionId)
            }
            if (tokenByUsername[stored.token.username] == value) {
                tokenByUsername.remove(stored.token.username)
            }

            true
        }

    /** Revoca la sesion de una conexion y la devuelve. */
    fun revokeByConnection(connectionId: String): SessionToken? =
        synchronized(lock) {
            val value = tokenByConnection.remove(connectionId)
                ?: return@synchronized null
            val stored = tokensByValue.remove(value)
                ?: return@synchronized null

            if (tokenByUsername[stored.token.username] == value) {
                tokenByUsername.remove(stored.token.username)
            }

            stored.token
        }

    /**
     * Revoca la sesion de un usuario.
     *
     * Devuelve la conexion que tenia la sesion, para que el servidor pueda
     * cerrarla si sigue abierta.
     */
    fun revokeByUsername(username: String): String? =
        synchronized(lock) {
            val value = tokenByUsername.remove(username)
                ?: return@synchronized null
            val stored = tokensByValue.remove(value)
                ?: return@synchronized null

            if (tokenByConnection[stored.connectionId] == value) {
                tokenByConnection.remove(stored.connectionId)
            }

            stored.connectionId
        }

    private data class StoredSession(
        val token: SessionToken,
        val connectionId: String,
    )

    companion object {
        const val DEFAULT_TTL_SECONDS = 28_800L
    }
}
