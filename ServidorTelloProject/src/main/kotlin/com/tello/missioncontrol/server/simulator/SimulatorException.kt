package com.tello.missioncontrol.server.simulator

/** Error controlado al arrancar o gestionar el simulador. */
class SimulatorException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)
