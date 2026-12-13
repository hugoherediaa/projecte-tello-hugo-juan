package com.tello.missioncontrol.server

import com.tello.missioncontrol.server.authentication.AuthService
import com.tello.missioncontrol.server.authentication.UserRepository
import com.tello.missioncontrol.server.authentication.UserRepositoryException
import com.tello.missioncontrol.server.queue.TurnManager
import com.tello.missioncontrol.server.queue.TurnQueue
import com.tello.missioncontrol.server.security.PasswordHasher
import com.tello.missioncontrol.server.security.TlsConfig
import com.tello.missioncontrol.server.security.TlsConfigException
import com.tello.missioncontrol.server.security.TokenService
import com.tello.missioncontrol.server.security.TurnTokenService
import com.tello.missioncontrol.server.simulator.DroneRuntime
import com.tello.missioncontrol.server.simulator.SimulatorException
import com.tello.missioncontrol.server.tcp.MessageDispatcher
import com.tello.missioncontrol.server.tcp.SessionCloseListener
import com.tello.missioncontrol.server.tcp.SessionRegistry
import com.tello.missioncontrol.server.tcp.TcpServer
import com.tello.missioncontrol.server.tcp.TcpTurnNotifier
import com.tello.missioncontrol.server.udp.DroneSafety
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

    if (config.turnDurationSeconds <= 0) {
        fail("turn.duration.seconds debe ser positivo.")
    }

    val userRepository = try {
        UserRepository.fromClasspath()
    } catch (exception: UserRepositoryException) {
        fail("No se pudo cargar users.json: ${exception.message}")
    }

    // Un unico registro para todos los canales: el TLS y el plano comparten
    // sesiones, de modo que un re-login cierre la conexion anterior.
    val sessionRegistry = SessionRegistry()

    val tokenService = TokenService(ttlSeconds = config.sessionTokenTtlSeconds)
    val authService = AuthService(
        userRepository = userRepository,
        passwordHasher = PasswordHasher(),
        tokenService = tokenService,
    )
    val turnTokenService = TurnTokenService(config.turnDurationSeconds)
    val turnManager = TurnManager(
        queue = TurnQueue(),
        turnTokens = turnTokenService,
        notifier = TcpTurnNotifier(sessionRegistry),
    )

    // El runtime decide entre Tello real y simulador y deja la telemetria
    // disponible para el resto del servidor.
    val droneRuntime = DroneRuntime(config)

    val dispatcher = MessageDispatcher(
        authService = authService,
        tokenService = tokenService,
        turnManager = turnManager,
    )
    val closeListener = SessionCloseListener { session ->
        val username = session.authenticatedUsername
        if (username != null) {
            turnManager.onDisconnected(username, session.id)
        }
    }

    val servers = buildList {
        if (config.tlsEnabled) {
            add(
                createTlsServer(
                    config = config,
                    dispatcher = dispatcher,
                    tokenService = tokenService,
                    sessionRegistry = sessionRegistry,
                    closeListener = closeListener,
                ),
            )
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
                    closeListener = closeListener,
                ),
            )
        }
    }

    Runtime.getRuntime().addShutdownHook(
        Thread {
            logger.info("Cerrando servidor...")
            servers.forEach { server -> server.close() }

            runBlocking {
                runCatching { droneRuntime.drone }
                    .getOrNull()
                    ?.let { controller -> DroneSafety(controller).landIfFlying() }
            }

            droneRuntime.close()
            turnManager.close()
        },
    )

    logSummary(config)

    try {
        runBlocking {
            droneRuntime.start()
            logger.info("Dron preparado en modo {}", droneRuntime.mode)

            coroutineScope {
                servers.forEach { server ->
                    launch { server.start() }
                }
            }
        }
    } catch (exception: SimulatorException) {
        logger.error("No se pudo iniciar el dron: {}", exception.message)
        droneRuntime.close()
        exitProcess(1)
    } catch (exception: Exception) {
        logger.error("No se pudo iniciar el servidor", exception)
    } finally {
        droneRuntime.close()
    }
}

private fun createTlsServer(
    config: ServerConfig,
    dispatcher: MessageDispatcher,
    tokenService: TokenService,
    sessionRegistry: SessionRegistry,
    closeListener: SessionCloseListener,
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
        closeListener = closeListener,
    )
}

private fun logSummary(config: ServerConfig) {
    logger.info("Tello Mission Control Hub - Fase 4")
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
    logger.info("Telemetria: difusion cada {} ms", config.telemetryBroadcastIntervalMs)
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
