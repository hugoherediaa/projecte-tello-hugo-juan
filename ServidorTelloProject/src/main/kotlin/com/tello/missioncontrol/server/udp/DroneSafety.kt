package com.tello.missioncontrol.server.udp

import com.tello.missioncontrol.shared.models.FlightCommand
import com.tello.missioncontrol.shared.models.FlightOrder
import com.tello.missioncontrol.shared.models.FlightResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory

/**
 * Aterriza el dron al apagar el servidor si la telemetria indica que esta en
 * vuelo. Si no hay telemetria o la altura es cero, no se envia ningun comando.
 */
class DroneSafety(
    private val controller: DroneController,
    private val timeoutMs: Long = DEFAULT_LAND_TIMEOUT_MS,
) {

    private val logger = LoggerFactory.getLogger(DroneSafety::class.java)

    suspend fun landIfFlying(): FlightResult? {
        val telemetry = controller.telemetry.value
        if (telemetry == null || telemetry.heightCm <= 0) {
            return null
        }

        logger.info(
            "Dron en vuelo a {} cm; intentando aterrizar antes de apagar",
            telemetry.heightCm,
        )

        return try {
            withTimeoutOrNull(timeoutMs) {
                controller.execute(
                    FlightOrder(
                        turnToken = SAFETY_TURN_TOKEN,
                        command = FlightCommand.LAND,
                    ),
                )
            }
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            logger.warn("No se pudo aterrizar al apagar: {}", exception.message)
            null
        }
    }

    companion object {
        const val DEFAULT_LAND_TIMEOUT_MS = 25_000L

        private const val SAFETY_TURN_TOKEN = "shutdown-safety"
    }
}
