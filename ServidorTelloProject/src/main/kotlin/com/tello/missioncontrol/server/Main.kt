package com.tello.missioncontrol.server

import com.tello.missioncontrol.server.tcp.TcpServer
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory

private val logger = LoggerFactory.getLogger("com.tello.missioncontrol.server.Main")

fun main() {
    val config = ServerConfig.load()
    val server = TcpServer(config)

    Runtime.getRuntime().addShutdownHook(
        Thread {
            logger.info("Cerrando servidor...")
            server.close()
        },
    )

    logger.info("Tello Mission Control Hub - Fase 2")
    logger.info(
        "TCP: {}:{} | TLS: {} | REST: {}:{}",
        config.tcpHost,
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
        "Turno: {} s | Token de sesion: {} s | Inactividad TCP: {} s",
        config.turnDurationSeconds,
        config.sessionTokenTtlSeconds,
        config.tcpIdleTimeoutSeconds,
    )

    try {
        runBlocking { server.start() }
    } catch (exception: Exception) {
        logger.error("No se pudo iniciar el servidor TCP", exception)
    }
}
