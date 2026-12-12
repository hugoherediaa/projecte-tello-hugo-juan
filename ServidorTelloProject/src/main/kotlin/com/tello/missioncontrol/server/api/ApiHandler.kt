package com.tello.missioncontrol.server.api

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpHandler
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.slf4j.LoggerFactory

/**
 * Enrutador HTTP de la API de solo lectura.
 *
 * Se registra tanto en `/api/v1` como en `/` para que cualquier ruta
 * desconocida devuelva JSON [ApiErrorCode.NOT_FOUND] en lugar del 404 de texto
 * plano de [com.sun.net.httpserver.HttpServer].
 *
 * Solo admite `GET`. El resto de metodos sobre una ruta conocida devuelve `405`
 * con `Allow: GET`. Las rutas desconocidas devuelven `404` sea cual sea el
 * metodo.
 *
 * Las llamadas suspendidas al estado del sistema se acotan con
 * [requestTimeoutMs]; un timeout devuelve `503` y un fallo inesperado `500` sin
 * detalles internos.
 */
internal class ApiHandler(
    private val queueProvider: QueueStateProvider,
    private val historyProvider: HistoryProvider,
    private val telemetryProvider: TelemetryProvider,
    private val historyDefaultLimit: Int,
    private val historyMaxLimit: Int,
    private val requestTimeoutMs: Long,
) : HttpHandler {

    private val logger = LoggerFactory.getLogger(ApiHandler::class.java)

    override fun handle(exchange: HttpExchange) {
        try {
            route(exchange)
        } catch (exception: Exception) {
            logger.error("Error inesperado atendiendo la API", exception)
            runCatching {
                respondError(
                    exchange = exchange,
                    status = STATUS_INTERNAL_ERROR,
                    code = ApiErrorCode.INTERNAL_ERROR,
                    message = MESSAGE_INTERNAL_ERROR,
                )
            }
        } finally {
            exchange.close()
        }
    }

    private fun route(exchange: HttpExchange) {
        val path = exchange.requestURI.path ?: "/"

        if (path !in KNOWN_PATHS) {
            respondError(
                exchange = exchange,
                status = STATUS_NOT_FOUND,
                code = ApiErrorCode.NOT_FOUND,
                message = MESSAGE_NOT_FOUND,
            )
            return
        }

        if (exchange.requestMethod != METHOD_GET) {
            respondError(
                exchange = exchange,
                status = STATUS_METHOD_NOT_ALLOWED,
                code = ApiErrorCode.METHOD_NOT_ALLOWED,
                message = MESSAGE_METHOD_NOT_ALLOWED,
                extraHeaders = mapOf(HEADER_ALLOW to METHOD_GET),
            )
            return
        }

        when (path) {
            QUEUE_PATH -> handleQueue(exchange)
            HISTORY_PATH -> handleHistory(exchange)
            TELEMETRY_PATH -> handleTelemetry(exchange)
        }
    }

    private fun handleQueue(exchange: HttpExchange) {
        when (val result = fetch { queueProvider.snapshot() }) {
            is FetchResult.Success -> respondJson(
                exchange = exchange,
                status = STATUS_OK,
                bytes = ApiJson.encodeUtf8(result.value.toResponse()),
            )

            FetchResult.Timeout -> respondServiceUnavailable(exchange)
            is FetchResult.Failure -> respondInternalError(exchange, result.error)
        }
    }

    private fun handleHistory(exchange: HttpExchange) {
        val limit = when (val parsed = parseLimit(exchange.requestURI.rawQuery)) {
            is LimitResult.Valid -> parsed.value

            LimitResult.Invalid -> {
                respondError(
                    exchange = exchange,
                    status = STATUS_BAD_REQUEST,
                    code = ApiErrorCode.INVALID_QUERY,
                    message = MESSAGE_INVALID_QUERY,
                )
                return
            }
        }

        when (val result = fetch { historyProvider.recent(limit) }) {
            is FetchResult.Success -> respondJson(
                exchange = exchange,
                status = STATUS_OK,
                bytes = ApiJson.encodeUtf8(result.value.toResponse(limit)),
            )

            FetchResult.Timeout -> respondServiceUnavailable(exchange)
            is FetchResult.Failure -> respondInternalError(exchange, result.error)
        }
    }

    private fun handleTelemetry(exchange: HttpExchange) {
        val snapshot = try {
            telemetryProvider.snapshot()
        } catch (exception: Exception) {
            respondInternalError(exchange, exception)
            return
        }

        respondJson(
            exchange = exchange,
            status = STATUS_OK,
            bytes = ApiJson.encodeUtf8(snapshot.toResponse()),
        )
    }

    /**
     * Parsea el parametro `limit` de `/history`.
     *
     * Sin `limit` se usa [historyDefaultLimit]. Un valor vacio, repetido, no
     * numerico, menor que 1 o mayor que [historyMaxLimit] es invalido. Los
     * parametros desconocidos se ignoran.
     */
    internal fun parseLimit(rawQuery: String?): LimitResult {
        if (rawQuery.isNullOrEmpty()) {
            return LimitResult.Valid(historyDefaultLimit)
        }

        var rawLimit: String? = null
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) {
                continue
            }

            val separator = pair.indexOf('=')
            val name = if (separator >= 0) pair.substring(0, separator) else pair
            if (name != LIMIT_PARAMETER) {
                continue
            }

            if (rawLimit != null) {
                return LimitResult.Invalid
            }
            rawLimit = if (separator >= 0) pair.substring(separator + 1) else ""
        }

        if (rawLimit == null) {
            return LimitResult.Valid(historyDefaultLimit)
        }

        val value = rawLimit.toIntOrNull() ?: return LimitResult.Invalid
        if (value !in 1..historyMaxLimit) {
            return LimitResult.Invalid
        }
        return LimitResult.Valid(value)
    }

    private fun <T> fetch(block: suspend () -> T): FetchResult<T> = try {
        FetchResult.Success(
            runBlocking {
                withTimeout(requestTimeoutMs) { block() }
            },
        )
    } catch (exception: TimeoutCancellationException) {
        logger.warn("La API supero el timeout de {} ms al leer el estado", requestTimeoutMs)
        FetchResult.Timeout
    } catch (exception: Exception) {
        FetchResult.Failure(exception)
    }

    private fun respondInternalError(exchange: HttpExchange, exception: Exception) {
        logger.error("Fallo interno leyendo el estado de la API", exception)
        respondError(
            exchange = exchange,
            status = STATUS_INTERNAL_ERROR,
            code = ApiErrorCode.INTERNAL_ERROR,
            message = MESSAGE_INTERNAL_ERROR,
        )
    }

    private fun respondServiceUnavailable(exchange: HttpExchange) {
        respondError(
            exchange = exchange,
            status = STATUS_SERVICE_UNAVAILABLE,
            code = ApiErrorCode.SERVICE_UNAVAILABLE,
            message = MESSAGE_SERVICE_UNAVAILABLE,
        )
    }

    private fun respondError(
        exchange: HttpExchange,
        status: Int,
        code: String,
        message: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ) {
        respondJson(
            exchange = exchange,
            status = status,
            bytes = ApiJson.encodeUtf8(
                ApiErrorResponse(error = ApiError(code = code, message = message)),
            ),
            extraHeaders = extraHeaders,
        )
    }

    private fun respondJson(
        exchange: HttpExchange,
        status: Int,
        bytes: ByteArray,
        extraHeaders: Map<String, String> = emptyMap(),
    ) {
        val headers = exchange.responseHeaders
        headers.set(HEADER_CONTENT_TYPE, CONTENT_TYPE_JSON)
        headers.set(HEADER_CACHE_CONTROL, CACHE_CONTROL_NO_STORE)
        extraHeaders.forEach { (name, value) -> headers.set(name, value) }

        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { body -> body.write(bytes) }
    }

    /** Resultado de resolver el parametro `limit`. */
    internal sealed interface LimitResult {

        data class Valid(val value: Int) : LimitResult

        data object Invalid : LimitResult
    }

    /** Resultado de una lectura acotada por timeout. */
    private sealed interface FetchResult<out T> {

        data class Success<T>(val value: T) : FetchResult<T>

        data object Timeout : FetchResult<Nothing>

        data class Failure(val error: Exception) : FetchResult<Nothing>
    }

    companion object {
        const val QUEUE_PATH = "/api/v1/queue"
        const val HISTORY_PATH = "/api/v1/history"
        const val TELEMETRY_PATH = "/api/v1/telemetry"

        const val METHOD_GET = "GET"

        const val HEADER_ALLOW = "Allow"
        const val HEADER_CONTENT_TYPE = "Content-Type"
        const val HEADER_CACHE_CONTROL = "Cache-Control"
        const val CONTENT_TYPE_JSON = "application/json; charset=utf-8"
        const val CACHE_CONTROL_NO_STORE = "no-store"

        const val STATUS_OK = 200
        const val STATUS_BAD_REQUEST = 400
        const val STATUS_NOT_FOUND = 404
        const val STATUS_METHOD_NOT_ALLOWED = 405
        const val STATUS_INTERNAL_ERROR = 500
        const val STATUS_SERVICE_UNAVAILABLE = 503

        const val LIMIT_PARAMETER = "limit"

        const val MESSAGE_INVALID_QUERY = "Parametro de consulta invalido."
        const val MESSAGE_NOT_FOUND = "Recurso no encontrado."
        const val MESSAGE_METHOD_NOT_ALLOWED = "Metodo no permitido."
        const val MESSAGE_INTERNAL_ERROR = "Error interno del servidor."
        const val MESSAGE_SERVICE_UNAVAILABLE = "El servicio no pudo responder a tiempo."

        private val KNOWN_PATHS = setOf(QUEUE_PATH, HISTORY_PATH, TELEMETRY_PATH)
    }
}
