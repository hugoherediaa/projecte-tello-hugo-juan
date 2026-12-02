package com.tello.missioncontrol.shared.protocol

/** Constantes comunes del contrato de comunicacion. */
object ProtocolConstants {
    const val PROTOCOL_NAME = "Tello Mission Control Protocol"

    const val DEFAULT_TCP_PORT = 5000
    const val DEFAULT_TLS_PORT = 5001
    const val DEFAULT_API_PORT = 8080
    const val TELLO_COMMAND_PORT = 8889
    const val TELLO_TELEMETRY_PORT = 8890

    /** Cada mensaje JSON ocupa exactamente una linea terminada en `\n`. */
    const val MESSAGE_TERMINATOR = "\n"
    const val MAX_MESSAGE_BYTES = 64 * 1024

    const val TURN_DURATION_SECONDS = 60
    const val HEARTBEAT_INTERVAL_SECONDS = 15
    const val HEARTBEAT_TIMEOUT_SECONDS = 45
    const val REQUEST_TIMEOUT_SECONDS = 5
    const val FLIGHT_ORDER_TIMEOUT_SECONDS = 12
    const val TELLO_COMMAND_TIMEOUT_SECONDS = 10
}
