package com.tello.missioncontrol.client.ui

import com.tello.missioncontrol.client.ClientSnapshot
import com.tello.missioncontrol.client.controls.TurnCountdown
import com.tello.missioncontrol.client.telemetry.TelemetryView
import com.tello.missioncontrol.shared.models.FlightResult
import com.tello.missioncontrol.shared.models.ParticipantState

/**
 * Panel de texto con el estado completo del cliente.
 *
 * Reune conexion, cola, turno, telemetria y ultimo vuelo en una sola vista para
 * que la CLI no tenga que describir cada dato por separado. El reloj se inyecta
 * para poder fijar la cuenta atras y la antiguedad de la telemetria en tests.
 */
class FlightControlPanel(
    private val telemetryView: TelemetryView = TelemetryView(),
    private val now: () -> Long = System::currentTimeMillis,
) {

    private val countdown = TurnCountdown(now)

    fun render(snapshot: ClientSnapshot): String {
        val nowEpochMs = now()

        return buildString {
            appendLine("=== Control de vuelo ===")
            appendLine("Conexion    : ${describeConnection(snapshot)}")
            appendLine("Estado      : ${snapshot.participantState}")
            appendLine("Cola        : ${describeQueue(snapshot)}")
            appendLine("Turno       : ${describeTurn(snapshot)}")
            appendLine("Telemetria  : ${describeTelemetry(snapshot, nowEpochMs)}")
            snapshot.lastFlightResult?.let { result ->
                appendLine("Ultima orden: ${describeFlight(result)}")
            }

            val error = snapshot.lastError
            if (error != null && error != snapshot.lastFlightResult?.error) {
                appendLine("Error       : ${error.code}: ${error.message}")
            }
        }.trimEnd()
    }

    private fun describeConnection(snapshot: ClientSnapshot): String = buildString {
        append(if (snapshot.connected) "conectada" else "desconectada")
        snapshot.username?.let { username ->
            append(" (").append(username).append(")")
        }
    }

    private fun describeQueue(snapshot: ClientSnapshot): String =
        when (snapshot.participantState) {
            ParticipantState.WAITING -> buildString {
                append("en cola")
                snapshot.queuePosition?.let { append(", posicion ").append(it) }
                snapshot.estimatedWaitSeconds?.let {
                    append(", espera ~").append(it).append(" s")
                }
            }

            ParticipantState.PILOTING -> "pilotando"
            ParticipantState.OBSERVING -> "fuera de la cola"
            ParticipantState.DISCONNECTED -> "sin conexion"
        }

    private fun describeTurn(snapshot: ClientSnapshot): String {
        val token = snapshot.turnToken ?: return "sin turno"
        return "${token.username}, ${countdown.format(token)}"
    }

    private fun describeTelemetry(
        snapshot: ClientSnapshot,
        nowEpochMs: Long,
    ): String = snapshot.telemetry
        ?.let { telemetry -> telemetryView.format(telemetry, nowEpochMs) }
        ?: "sin datos"

    private fun describeFlight(result: FlightResult): String = buildString {
        append(result.command)
        append(if (result.accepted) " aceptada" else " rechazada")

        val detail = result.error
            ?.let { error -> "${error.code}: ${error.message}" }
            ?: result.droneResponse
        detail?.let { append(" (").append(it).append(")") }
    }
}
