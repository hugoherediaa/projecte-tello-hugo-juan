package com.tello.missioncontrol.server.simulator

/** Modo de funcionamiento del dron configurado en `tello.mode`. */
enum class DroneMode {
    AUTO,
    REAL,
    SIMULATOR;

    companion object {
        fun parse(value: String): DroneMode =
            entries.firstOrNull { it.name.equals(value.trim(), ignoreCase = true) }
                ?: throw IllegalArgumentException(
                    "Modo de dron desconocido: '$value'. Valores validos: ${entries.joinToString()}",
                )
    }
}
