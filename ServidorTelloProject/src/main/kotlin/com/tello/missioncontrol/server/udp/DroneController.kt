package com.tello.missioncontrol.server.udp

import com.tello.missioncontrol.shared.models.FlightOrder
import com.tello.missioncontrol.shared.models.FlightResult
import com.tello.missioncontrol.shared.models.Telemetry
import kotlinx.coroutines.flow.StateFlow
import java.io.Closeable

/**
 * Interfaz interna entre el servidor y el dron.
 *
 * El resto del servidor (TCP, cola, API) solo ve ordenes de vuelo y telemetria;
 * no conoce sockets, puertos ni el formato del SDK del Tello.
 */
interface DroneController : Closeable {

    /** Ultima telemetria normalizada, o null mientras no llegue ninguna. */
    val telemetry: StateFlow<Telemetry?>

    /** Entra en modo SDK y arranca la recepcion de telemetria. */
    suspend fun connect()

    /**
     * Ejecuta una orden de vuelo.
     *
     * Nunca lanza excepciones de red: los fallos se devuelven en
     * [FlightResult.error] para que la capa TCP decida que responder.
     */
    suspend fun execute(order: FlightOrder): FlightResult
}
