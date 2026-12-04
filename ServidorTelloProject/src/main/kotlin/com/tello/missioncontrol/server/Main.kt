package com.tello.missioncontrol.server

import com.tello.missioncontrol.server.simulator.DroneRuntime
import com.tello.missioncontrol.server.tcp.TcpServer
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory

private val logger = LoggerFactory.getLogger("com.tello.missioncontrol.server.Main")

fun main() {
    val config = ServerConfig.load()
    val server = TcpServer(config)
    val drone = DroneRuntime(config)

    Runtime.getRuntime().addShutdownHook(
        Thread {
            logger.info("Cerrando servidor...")
            drone.close()
            server.close()
        },
    )

    logger.info("Tello Mission Control Hub - Fase 3")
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
        "Dron: modo {} | deteccion {} ms | simulador {}:{}",
        config.telloMode,
        config.telloDetectionTimeoutMs,
        config.simulatorHost,
        config.telloCommandPort,
    )
    logger.info(
        "Turno: {} s | Token de sesion: {} s | Inactividad TCP: {} s",
        config.turnDurationSeconds,
        config.sessionTokenTtlSeconds,
        config.tcpIdleTimeoutSeconds,
    )

    try {
        runBlocking {
            drone.start()
            logger.info("Dron preparado en modo {}", drone.mode)
            server.start()
        }
    } catch (exception: Exception) {
        logger.error("No se pudo iniciar el servidor", exception)
    } finally {
        drone.close()
    }
}
