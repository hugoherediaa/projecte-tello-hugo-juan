package com.tello.missioncontrol.server.security

import com.tello.missioncontrol.shared.models.TurnToken
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock
import java.util.UUID

/** Resultado de validar un token de turno. */
sealed interface TurnTokenValidation {

    data class Valid(val token: TurnToken) : TurnTokenValidation

    data object Missing : TurnTokenValidation

    data object Unknown : TurnTokenValidation

    data object Expired : TurnTokenValidation

    data object WrongConnection : TurnTokenValidation

    data object WrongUser : TurnTokenValidation
}

/**
 * Gestion de tokens de turno en memoria.
 *
 * Solo puede haber un token de turno activo a la vez: emitir uno nuevo revoca
 * el anterior. El token esta ligado a un usuario y a una conexion concretos y
 * caduca a los [durationMillis] milisegundos.
 *
 * El [Clock] es inyectable para poder probar la caducidad sin esperar. El valor
 * del token nunca se escribe en logs.
 */
class TurnTokenService private constructor(
    val durationMillis: Long,
    val sessionSeconds: Int,
    private val clock: Clock,
) {

    constructor(
        turnDurationSeconds: Int = DEFAULT_TURN_SECONDS,
        clock: Clock = Clock.systemUTC(),
    ) : this(
        durationMillis = turnDurationSeconds * 1000L,
        sessionSeconds = turnDurationSeconds,
        clock = clock,
    )

    /** Constructor para pruebas que necesitan turnos de menos de un segundo. */
    constructor(
        turnDurationMillis: Long,
        clock: Clock,
    ) : this(
        durationMillis = turnDurationMillis,
        sessionSeconds = ((turnDurationMillis + 999L) / 1000L).toInt(),
        clock = clock,
    )

    private val mutex = Mutex()
    private var activeTurn: StoredTurn? = null

    init {
        require(durationMillis > 0) {
            "La duracion del turno debe ser positiva."
        }
    }

    /** Token activo, o null si no hay ninguno. */
    suspend fun activeToken(): TurnToken? = mutex.withLock {
        activeTurn?.token
    }

    /**
     * Emite un token de turno para [username] en [connectionId].
     *
     * Si habia un token activo (de este usuario u otro), queda invalidado: solo
     * puede existir un token de turno a la vez.
     */
    suspend fun issue(username: String, connectionId: String): TurnToken {
        require(username.isNotBlank()) { "El username no puede estar vacio." }
        require(connectionId.isNotBlank()) { "El connectionId no puede estar vacio." }

        return mutex.withLock {
            val issuedAt = clock.millis()
            val token = TurnToken(
                value = UUID.randomUUID().toString(),
                username = username,
                issuedAtEpochMs = issuedAt,
                expiresAtEpochMs = issuedAt + durationMillis,
                sessionSeconds = sessionSeconds,
            )

            activeTurn = StoredTurn(token = token, connectionId = connectionId)
            token
        }
    }

    /**
     * Valida [value] para [username] en [connectionId].
     *
     * Comprueba en este orden: ausencia, token desconocido, usuario, conexion y
     * caducidad.
     */
    suspend fun validate(
        value: String?,
        username: String,
        connectionId: String,
    ): TurnTokenValidation = mutex.withLock {
        if (value.isNullOrBlank()) {
            return@withLock TurnTokenValidation.Missing
        }

        val stored = activeTurn
            ?: return@withLock TurnTokenValidation.Unknown

        if (stored.token.value != value) {
            return@withLock TurnTokenValidation.Unknown
        }
        if (stored.token.username != username) {
            return@withLock TurnTokenValidation.WrongUser
        }
        if (stored.connectionId != connectionId) {
            return@withLock TurnTokenValidation.WrongConnection
        }
        if (clock.millis() >= stored.token.expiresAtEpochMs) {
            return@withLock TurnTokenValidation.Expired
        }

        TurnTokenValidation.Valid(stored.token)
    }

    /** Revoca el token [value] si es el activo. Devuelve true si lo era. */
    suspend fun revoke(value: String): Boolean = mutex.withLock {
        val stored = activeTurn
        if (stored != null && stored.token.value == value) {
            activeTurn = null
            true
        } else {
            false
        }
    }

    /** Descarta el token activo, si hay alguno. */
    suspend fun revokeActive() {
        mutex.withLock {
            activeTurn = null
        }
    }

    private data class StoredTurn(
        val token: TurnToken,
        val connectionId: String,
    )

    companion object {
        const val DEFAULT_TURN_SECONDS = 60
    }
}
