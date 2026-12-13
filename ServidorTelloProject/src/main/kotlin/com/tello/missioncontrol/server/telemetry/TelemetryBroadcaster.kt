package com.tello.missioncontrol.server.telemetry

import com.tello.missioncontrol.server.tcp.SessionRegistry
import com.tello.missioncontrol.shared.models.Telemetry
import com.tello.missioncontrol.shared.protocol.MessageType
import com.tello.missioncontrol.shared.protocol.ProtocolCodec
import com.tello.missioncontrol.shared.protocol.ProtocolMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.io.Closeable
import java.time.Clock

/**
 * Difunde la telemetria del dron a los clientes autenticados.
 *
 * Escucha la ultima muestra publicada por el dron y envia un mensaje
 * `TELEMETRY` como evento espontaneo (`requestId` y `sessionToken` nulos). Para
 * no saturar el canal, como mucho envia una muestra cada [intervalMs]: si el
 * dron publica mas rapido, se queda con la ultima y espera al siguiente hueco.
 *
 * Solo se envia a sesiones autenticadas. El fallo de un cliente se registra y se
 * aisla: no impide que el resto siga recibiendo telemetria.
 */
class TelemetryBroadcaster(
    private val telemetry: StateFlow<Telemetry?>,
    private val sessions: SessionRegistry,
    private val intervalMs: Long = DEFAULT_INTERVAL_MS,
    private val clock: Clock = Clock.systemUTC(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : Closeable {

    init {
        require(intervalMs > 0) { "El intervalo de difusion debe ser positivo." }
    }

    private val logger = LoggerFactory.getLogger(TelemetryBroadcaster::class.java)
    private var job: Job? = null

    /** Arranca el bucle de difusion. Llamarlo dos veces no duplica el envio. */
    fun start() {
        if (job?.isActive == true) {
            return
        }
        job = scope.launch { loop() }
    }

    private suspend fun loop() {
        var lastSentAtMs: Long? = null

        telemetry.filterNotNull().collect { sample ->
            // StateFlow es conflado: mientras se espera al hueco, las muestras
            // intermedias se descartan y solo se envia la ultima disponible.
            val elapsed = lastSentAtMs?.let { last -> clock.millis() - last }
            if (elapsed != null && elapsed < intervalMs) {
                delay(intervalMs - elapsed)
            }

            lastSentAtMs = clock.millis()
            broadcast(sample)
        }
    }

    /** Envia [sample] a cada sesion autenticada, aislando los fallos. */
    suspend fun broadcast(sample: Telemetry) {
        val message = ProtocolMessage(
            type = MessageType.TELEMETRY,
            payload = ProtocolCodec.encodePayload(sample),
        )

        sessions.authenticatedSnapshot().forEach { session ->
            try {
                session.send(message)
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                logger.debug(
                    "No se pudo enviar telemetria al cliente {}: {}",
                    session.shortId,
                    exception.message,
                )
            }
        }
    }

    override fun close() {
        job?.cancel()
        job = null
        scope.cancel()
    }

    companion object {
        const val DEFAULT_INTERVAL_MS = 500L
    }
}
