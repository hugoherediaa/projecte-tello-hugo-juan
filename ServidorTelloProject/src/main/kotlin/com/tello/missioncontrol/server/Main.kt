package com.tello.missioncontrol.server

import org.slf4j.LoggerFactory

private val logger = LoggerFactory.getLogger("com.tello.missioncontrol.server.Main")

fun main() {
    val config = ServerConfig.load()

    logger.info("Tello Mission Control Hub - esqueleto del servidor")
    logger.info(
        "TCP: {} | TLS: {} | REST: {}:{}",
        config.tcpPort,
        config.tlsPort,
        config.apiHost,
        config.apiPort,
    )
    logger.info(
        "Tello: {} (comandos: {}, telemetria: {})",
        config.telloHost,
        config.telloCommandPort,
        config.telloTelemetryPort,
    )
    logger.info(
        "Turno: {} s | Token de sesion: {} s",
        config.turnDurationSeconds,
        config.sessionTokenTtlSeconds,
    )
    logger.info("Fase 1: estructura y contrato preparados; sin logica de red todavia.")
}
