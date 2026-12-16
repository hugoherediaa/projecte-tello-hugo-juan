package com.tello.missioncontrol.server

import com.tello.missioncontrol.server.api.ApiServer
import com.tello.missioncontrol.server.api.asHistoryProvider
import com.tello.missioncontrol.server.api.asQueueProvider
import com.tello.missioncontrol.server.api.asTelemetryProvider
import com.tello.missioncontrol.server.authentication.AuthService
import com.tello.missioncontrol.server.authentication.UserRepository
import com.tello.missioncontrol.server.authentication.UserRepositoryException
import com.tello.missioncontrol.server.history.TurnHistoryStore
import com.tello.missioncontrol.server.queue.TurnManager
import com.tello.missioncontrol.server.queue.TurnQueue
import com.tello.missioncontrol.server.security.PasswordHasher
import com.tello.missioncontrol.server.security.TlsConfig
import com.tello.missioncontrol.server.security.TlsConfigException
import com.tello.missioncontrol.server.security.TokenService
import com.tello.missioncontrol.server.security.TurnTokenService
import com.tello.missioncontrol.server.simulator.DroneMode
import com.tello.missioncontrol.server.simulator.DroneRuntime
import com.tello.missioncontrol.server.simulator.SimulatorException
import com.tello.missioncontrol.server.telemetry.TelemetryBroadcaster
import com.tello.missioncontrol.server.telemetry.TelemetryMode
import com.tello.missioncontrol.server.telemetry.TelemetryService
import com.tello.missioncontrol.server.tcp.MessageDispatcher
import com.tello.missioncontrol.server.tcp.SessionCloseListener
import com.tello.missioncontrol.server.tcp.SessionRegistry
import com.tello.missioncontrol.server.tcp.TcpServer
import com.tello.missioncontrol.server.tcp.TcpTurnNotifier
import com.tello.missioncontrol.server.udp.DroneSafety
import com.tello.missioncontrol.shared.config.ConfigPaths
import com.tello.missioncontrol.shared.models.Telemetry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicReference
import kotlin.system.exitProcess

private val logger = LoggerFactory.getLogger("com.tello.missioncontrol.server.Main")

fun main() {
    val config = ServerConfig.load()

    try {
        config.validate()
    } catch (exception: IllegalArgumentException) {
        fail(exception.message ?: "Configuracion de la API invalida.")
    }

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
    val historyStore = TurnHistoryStore(maxEntries = config.apiHistoryMaxEntries)
    val turnManager = TurnManager(
        queue = TurnQueue(),
        turnTokens = turnTokenService,
        notifier = TcpTurnNotifier(sessionRegistry),
        history = historyStore,
    )

    // Referencia al runtime activo. El dron arranca despues de construir el
    // despachador, asi que este lo consulta mediante una funcion.
    val droneRuntimeRef = AtomicReference<DroneRuntime?>(null)

    val dispatcher = MessageDispatcher(
        authService = authService,
        tokenService = tokenService,
        turnManager = turnManager,
        droneProvider = { droneRuntimeRef.get()?.drone },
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

    // Estado de telemetria que consumira la API. Sin dron habilitado el modo es
    // DISABLED; con el habilitado se queda en UNKNOWN hasta que el arranque
    // termine correctamente. TelemetryService solo lee estos flows: los hilos
    // HTTP nunca tocan DroneRuntime.
    val telemetryMode = MutableStateFlow(
        if (config.droneEnabled) TelemetryMode.UNKNOWN else TelemetryMode.DISABLED,
    )
    val telemetrySamples = MutableStateFlow<Telemetry?>(null)
    val telemetryService = TelemetryService(
        telemetry = telemetrySamples,
        mode = telemetryMode,
        maxAgeMs = config.apiTelemetryMaxAgeMs,
    )
    val telemetryBridgeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Reutiliza las muestras que publica el puente del dron: el broadcaster no
    // depende del runtime y puede vivir aunque el dron este desactivado.
    val telemetryBroadcaster = TelemetryBroadcaster(
        telemetry = telemetrySamples,
        sessions = sessionRegistry,
        intervalMs = config.telemetryBroadcastIntervalMs.toLong(),
    )

    val apiServer = ApiServer(
        host = config.apiHost,
        port = config.apiPort,
        queueProvider = turnManager.asQueueProvider(),
        historyProvider = historyStore.asHistoryProvider(),
        telemetryProvider = telemetryService.asTelemetryProvider(),
        historyDefaultLimit = config.apiHistoryDefaultLimit,
        historyMaxLimit = config.apiHistoryMaxLimit,
        enabled = config.apiEnabled,
    )

    // El hook se registra antes de arrancar la API o el dron para que ambos se
    // cierren aunque el arranque falle a medias.
    Runtime.getRuntime().addShutdownHook(
        Thread {
            logger.info("Cerrando servidor...")
            apiServer.close()
            servers.forEach { server -> server.close() }

            // Si el dron sigue en vuelo, intentar aterrizar antes de cerrar el
            // runtime. Con el dron desactivado no hay controlador y no se hace
            // nada.
            runBlocking {
                runCatching { droneRuntimeRef.get()?.drone }
                    .getOrNull()
                    ?.let { controller -> DroneSafety(controller).landIfFlying() }
            }

            telemetryBroadcaster.close()
            telemetryBridgeScope.cancel()
            turnManager.close()
            runBlocking { historyStore.close() }
            droneRuntimeRef.getAndSet(null)?.close()
        },
    )

    try {
        apiServer.start()
    } catch (exception: Exception) {
        apiServer.close()
        fail(
            "No se pudo abrir la API REST en ${config.apiHost}:${config.apiPort}: " +
                exception.message,
        )
    }

    logSummary(config, apiServer.boundPort)

    try {
        runBlocking {
            droneRuntimeRef.set(
                startDroneIfEnabled(
                    config = config,
                    telemetryMode = telemetryMode,
                    telemetrySamples = telemetrySamples,
                    bridgeScope = telemetryBridgeScope,
                ),
            )
            telemetryBroadcaster.start()

            coroutineScope {
                servers.forEach { server ->
                    launch { server.start() }
                }
            }
        }
    } catch (exception: SimulatorException) {
        logger.error("No se pudo iniciar el dron: {}", exception.message)
        droneRuntimeRef.getAndSet(null)?.close()
        exitProcess(1)
    } catch (exception: Exception) {
        logger.error("No se pudo iniciar el servidor", exception)
    } finally {
        telemetryBroadcaster.close()
        droneRuntimeRef.getAndSet(null)?.close()
    }
}

/**
 * Arranca el dron solo si `server.drone.enabled` esta activo.
 *
 * Devuelve null cuando el dron esta desactivado o cuando el arranque falla. Un
 * fallo no aborta el servidor: el modo queda en [TelemetryMode.UNKNOWN] y la API
 * sigue respondiendo sin telemetria.
 */
private suspend fun startDroneIfEnabled(
    config: ServerConfig,
    telemetryMode: MutableStateFlow<TelemetryMode>,
    telemetrySamples: MutableStateFlow<Telemetry?>,
    bridgeScope: CoroutineScope,
): DroneRuntime? {
    if (!config.droneEnabled) {
        logger.info("Dron desactivado por configuracion (server.drone.enabled=false)")
        telemetryMode.value = TelemetryMode.DISABLED
        return null
    }

    val runtime = DroneRuntime(config)
    return try {
        runtime.start()
        telemetryMode.value = runtime.mode.toTelemetryMode()
        bridgeScope.launch {
            runtime.drone.telemetry.collect { sample -> telemetrySamples.value = sample }
        }
        logger.info("Dron listo en modo {}", telemetryMode.value)
        runtime
    } catch (exception: Exception) {
        logger.error(
            "No se pudo arrancar el dron; el servidor seguira sin telemetria",
            exception,
        )
        telemetryMode.value = TelemetryMode.UNKNOWN
        runCatching { runtime.close() }
            .onFailure { closeException ->
                logger.warn("No se pudo cerrar el arranque parcial del dron", closeException)
            }
        null
    }
}

private fun DroneMode.toTelemetryMode(): TelemetryMode = when (this) {
    DroneMode.REAL -> TelemetryMode.REAL
    DroneMode.SIMULATOR -> TelemetryMode.SIMULATOR
    DroneMode.AUTO -> error("El modo AUTO no deberia publicarse en la API")
}

private fun createTlsServer(
    config: ServerConfig,
    dispatcher: MessageDispatcher,
    tokenService: TokenService,
    sessionRegistry: SessionRegistry,
    closeListener: SessionCloseListener,
): TcpServer {
    val password = config.tlsKeystorePassword
    if (password.isBlank()) {
        fail(
            "Falta la contrasena del keystore TLS. Configura " +
                "server.tls.keystore.password o SERVER_TLS_KEYSTORE_PASSWORD.",
        )
    }

    val tlsConfig = try {
        TlsConfig.load(
            keystorePath = ConfigPaths.resolve(config.tlsKeystorePath),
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

private fun logSummary(config: ServerConfig, apiPort: Int?) {
    logger.info("Tello Mission Control Hub - Fase 5")
    logger.info(
        "TCP TLS: {}:{} ({}) | TCP plano: {}:{} ({})",
        config.tcpHost,
        config.tlsPort,
        if (config.tlsEnabled) "activo" else "desactivado",
        config.tcpHost,
        config.tcpPort,
        if (config.plainTcpEnabled) "activo" else "desactivado",
    )
    if (apiPort != null) {
        logger.info("API REST: http://{}:{}/api/v1", config.apiHost, apiPort)
    } else {
        logger.info("API REST: desactivada")
    }
    logger.info(
        "Tello: {} (comandos: {}, telemetria: {})",
        config.telloHost,
        config.telloCommandPort,
        config.telloTelemetryPort,
    )
    logger.info("Telemetria: difusion cada {} ms", config.telemetryBroadcastIntervalMs)
    logger.info(
        "Dron: modo {} | deteccion {} ms | simulador {}:{} | arranque {}",
        config.telloMode,
        config.telloDetectionTimeoutMs,
        config.simulatorHost,
        config.telloCommandPort,
        if (config.droneEnabled) "habilitado" else "desactivado",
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
