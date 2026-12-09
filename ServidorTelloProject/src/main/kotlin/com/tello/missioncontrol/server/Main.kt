package com.tello.missioncontrol.server

import com.tello.missioncontrol.server.authentication.AuthService
import com.tello.missioncontrol.server.authentication.UserRepository
import com.tello.missioncontrol.server.authentication.UserRepositoryException
import com.tello.missioncontrol.server.security.PasswordHasher
import com.tello.missioncontrol.server.security.TlsConfig
import com.tello.missioncontrol.server.security.TlsConfigException
import com.tello.missioncontrol.server.security.TokenService
import com.tello.missioncontrol.server.tcp.MessageDispatcher
import com.tello.missioncontrol.server.tcp.SessionRegistry
import com.tello.missioncontrol.server.tcp.TcpServer
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import java.nio.file.Path
import kotlin.system.exitProcess

private val logger = LoggerFactory.getLogger("com.tello.missioncontrol.server.Main")

private const val KEYSTORE_PASSWORD_ENV = "SERVER_TLS_KEYSTORE_PASSWORD"

fun main() {
    val config = ServerConfig.load()

    if (!config.tlsEnabled && !config.plainTcpEnabled) {
        fail(
            "No hay ningun canal TCP habilitado. " +
                "Activa server.tls.enabled o server.tcp.plain.enabled.",
        )
    }

    val userRepository = try {
        UserRepository.fromClasspath()
    } catch (exception: UserRepositoryException) {
        fail("No se pudo cargar users.json: ${exception.message}")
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

    // Un unico registro para todos los canales: el TLS y el plano comparten
    // sesiones, de modo que un re-login cierre la conexion anterior.
    val sessionRegistry = SessionRegistry()

    val servers = buildList {
        if (config.tlsEnabled) {
            add(createTlsServer(config, dispatcher, tokenService, sessionRegistry))
        }
        if (config.plainTcpEnabled) {
            add(
                TcpServer(
                    config = config,
                    dispatcher = dispatcher,
                    tokenService = tokenService,
                    registry = sessionRegistry,
                    secureChannel = false,
                    listenPort = config.tcpPort,
                ),
            )
        }
    }

    Runtime.getRuntime().addShutdownHook(
        Thread {
            logger.info("Cerrando servidor...")
            servers.forEach { server -> server.close() }
        },
    )

    logSummary(config)

    try {
        runBlocking {
            coroutineScope {
                servers.forEach { server ->
                    launch { server.start() }
                }
            }
        }
    } catch (exception: Exception) {
        logger.error("No se pudo iniciar el servidor", exception)
    }
}

private fun createTlsServer(
    config: ServerConfig,
    dispatcher: MessageDispatcher,
    tokenService: TokenService,
    sessionRegistry: SessionRegistry,
): TcpServer {
    val password = System.getenv(KEYSTORE_PASSWORD_ENV)
    if (password.isNullOrEmpty()) {
        fail("Falta la variable de entorno $KEYSTORE_PASSWORD_ENV para abrir el keystore TLS.")
    }

    val tlsConfig = try {
        TlsConfig.load(
            keystorePath = Path.of(config.tlsKeystorePath),
            keystoreType = config.tlsKeystoreType,
            keystorePassword = password.toCharArray(),
        )
    } catch (exception: TlsConfigException) {
        fail("No se pudo configurar TLS: ${exception.message}")
    }

    return TcpServer(
        config = config,
        dispatcher = dispatcher,
        tokenService = tokenService,
        registry = sessionRegistry,
        secureChannel = true,
        socketFactory = tlsConfig.sslContext.serverSocketFactory,
        listenPort = config.tlsPort,
    )
}

private fun logSummary(config: ServerConfig) {
    logger.info("Tello Mission Control Hub - Fase 3")
    logger.info(
        "TCP TLS: {}:{} ({}) | TCP plano: {}:{} ({})",
        config.tcpHost,
        config.tlsPort,
        if (config.tlsEnabled) "activo" else "desactivado",
        config.tcpHost,
        config.tcpPort,
        if (config.plainTcpEnabled) "activo" else "desactivado",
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
        "Turno: {} s | Token de sesion: {} s | Intentos de login: {} | Inactividad TCP: {} s",
        config.turnDurationSeconds,
        config.sessionTokenTtlSeconds,
        config.maxLoginAttempts,
        config.tcpIdleTimeoutSeconds,
    )
}

private fun fail(message: String): Nothing {
    logger.error(message)
    exitProcess(1)
}
