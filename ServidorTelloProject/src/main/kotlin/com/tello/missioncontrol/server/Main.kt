package com.tello.missioncontrol.server

import com.tello.missioncontrol.server.authentication.AuthService
import com.tello.missioncontrol.server.authentication.UserRepository
import com.tello.missioncontrol.server.authentication.UserRepositoryException
import com.tello.missioncontrol.server.security.PasswordHasher
import com.tello.missioncontrol.server.security.TokenService
import com.tello.missioncontrol.server.tcp.MessageDispatcher
import com.tello.missioncontrol.server.tcp.TcpServer
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory

private val logger = LoggerFactory.getLogger("com.tello.missioncontrol.server.Main")

fun main() {
    val config = ServerConfig.load()

    val userRepository = try {
        UserRepository.fromClasspath()
    } catch (exception: UserRepositoryException) {
        logger.error("No se pudo cargar users.json: {}", exception.message)
        return
    }

    val tokenService = TokenService(ttlSeconds = config.sessionTokenTtlSeconds)
    val authService = AuthService(
        userRepository = userRepository,
        passwordHasher = PasswordHasher(),
        tokenService = tokenService,
    )
    val dispatcher = MessageDispatcher(
        authService = authService,
        tokenService = tokenService,
    )
    val server = TcpServer(
        config = config,
        dispatcher = dispatcher,
        tokenService = tokenService,
        // El canal plano no acepta login; el TLS del Punto 7 pasara true.
        secureChannel = false,
    )

    Runtime.getRuntime().addShutdownHook(
        Thread {
            logger.info("Cerrando servidor...")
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
        "Turno: {} s | Token de sesion: {} s | Intentos de login: {} | Inactividad TCP: {} s",
        config.turnDurationSeconds,
        config.sessionTokenTtlSeconds,
        config.maxLoginAttempts,
        config.tcpIdleTimeoutSeconds,
    )

    try {
        runBlocking { server.start() }
    } catch (exception: Exception) {
        logger.error("No se pudo iniciar el servidor TCP", exception)
    }
}
