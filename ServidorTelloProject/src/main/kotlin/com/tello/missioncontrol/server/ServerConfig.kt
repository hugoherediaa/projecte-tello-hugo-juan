package com.tello.missioncontrol.server

import java.util.Properties

/**
 * Configuracion base del servidor.
 *
 * Los valores se leen de `server.properties` y pueden sobrescribirse con variables
 * de entorno equivalentes. Por ejemplo, `server.tcp.port` se puede sobrescribir
 * con `SERVER_TCP_PORT`.
 */
data class ServerConfig(
    val tcpHost: String = "0.0.0.0",
    val tcpPort: Int = 5000,
    val tcpIdleTimeoutSeconds: Int = 45,
    val tlsPort: Int = 5001,
    val apiEnabled: Boolean = true,
    val apiHost: String = "127.0.0.1",
    val apiPort: Int = 8080,
    val apiHistoryMaxEntries: Int = 200,
    val apiHistoryDefaultLimit: Int = 50,
    val apiHistoryMaxLimit: Int = 200,
    val apiTelemetryMaxAgeMs: Long = 5_000L,
    val droneEnabled: Boolean = true,
    val telloHost: String = "192.168.10.1",
    val telloCommandPort: Int = 8889,
    val telloTelemetryPort: Int = 8890,
    val telloMode: String = "auto",
    val telloDetectionTimeoutMs: Int = 1_500,
    val simulatorHost: String = "127.0.0.1",
    val simulatorReadyTimeoutMs: Int = 10_000,
    val simulatorStateIntervalMs: Int = 500,
    val simulatorInitialBattery: Int = 87,
    val telemetryBroadcastIntervalMs: Int = 500,
    val turnDurationSeconds: Int = 60,
    val sessionTokenTtlSeconds: Long = 28_800,
    val maxLoginAttempts: Int = 3,
    val plainTcpEnabled: Boolean = false,
    val tlsEnabled: Boolean = true,
    val tlsKeystorePath: String = "config/tello-keystore.p12",
    val tlsKeystoreType: String = "PKCS12",
    val tlsKeystorePassword: String = "changeit",
) {

    /**
     * Valida las claves de la API que se usan al arrancar.
     *
     * Lanza [IllegalArgumentException] con un mensaje que incluye el nombre de
     * la clave para que [Main] pueda abortar con un error claro.
     */
    fun validate() {
        require(apiHost.isNotBlank()) {
            "server.api.host no puede estar vacio."
        }
        require(apiPort in 0..MAX_PORT) {
            "server.api.port debe estar entre 0 y $MAX_PORT."
        }
        require(apiHistoryMaxEntries > 0) {
            "server.api.history.max.entries debe ser positivo."
        }
        require(apiHistoryMaxLimit > 0) {
            "server.api.history.max.limit debe ser positivo."
        }
        require(apiHistoryDefaultLimit in 1..apiHistoryMaxLimit) {
            "server.api.history.default.limit debe estar entre 1 y " +
                "server.api.history.max.limit."
        }
        require(apiTelemetryMaxAgeMs > 0) {
            "server.api.telemetry.max.age.ms debe ser positivo."
        }
    }

    companion object {
        private const val RESOURCE_NAME = "/server.properties"
        private const val MAX_PORT = 65_535

        fun load(): ServerConfig = from(loadProperties())

        internal fun from(properties: Properties): ServerConfig =
            ServerConfig(
                tcpHost = properties.stringValue("server.tcp.host", "0.0.0.0"),
                tcpPort = properties.intValue("server.tcp.port", 5000),
                tcpIdleTimeoutSeconds = properties.intValue("server.tcp.idle.timeout.seconds", 45),
                tlsPort = properties.intValue("server.tls.port", 5001),
                apiEnabled = properties.booleanValue("server.api.enabled", true),
                apiHost = properties.stringValue("server.api.host", "127.0.0.1"),
                apiPort = properties.intValue("server.api.port", 8080),
                apiHistoryMaxEntries = properties.intValue(
                    "server.api.history.max.entries",
                    200,
                ),
                apiHistoryDefaultLimit = properties.intValue(
                    "server.api.history.default.limit",
                    50,
                ),
                apiHistoryMaxLimit = properties.intValue(
                    "server.api.history.max.limit",
                    200,
                ),
                apiTelemetryMaxAgeMs = properties.longValue(
                    "server.api.telemetry.max.age.ms",
                    5_000L,
                ),
                droneEnabled = properties.booleanValue("server.drone.enabled", true),
                telloHost = properties.stringValue("tello.host", "192.168.10.1"),
                telloCommandPort = properties.intValue("tello.command.port", 8889),
                telloTelemetryPort = properties.intValue("tello.telemetry.port", 8890),
                telloMode = properties.stringValue("tello.mode", "auto"),
                telloDetectionTimeoutMs = properties.intValue("tello.detection.timeout.ms", 1_500),
                simulatorHost = properties.stringValue("simulator.host", "127.0.0.1"),
                simulatorReadyTimeoutMs = properties.intValue("simulator.ready.timeout.ms", 10_000),
                simulatorStateIntervalMs = properties.intValue("simulator.state.interval.ms", 500),
                simulatorInitialBattery = properties.intValue("simulator.initial.battery", 87),
                telemetryBroadcastIntervalMs = properties.intValue(
                    "telemetry.broadcast.interval.ms",
                    500,
                ),
                turnDurationSeconds = properties.intValue("turn.duration.seconds", 60),
                sessionTokenTtlSeconds = properties.longValue("session.token.ttl.seconds", 28_800L),
                maxLoginAttempts = properties.intValue("auth.max.login.attempts", 3),
                plainTcpEnabled = properties.booleanValue("server.tcp.plain.enabled", false),
                tlsEnabled = properties.booleanValue("server.tls.enabled", true),
                tlsKeystorePath = properties.stringValue(
                    "server.tls.keystore.path",
                    "config/tello-keystore.p12",
                ),
                tlsKeystoreType = properties.stringValue("server.tls.keystore.type", "PKCS12"),
                tlsKeystorePassword = properties.stringValue(
                    "server.tls.keystore.password",
                    "changeit",
                ),
            )

        private fun loadProperties(): Properties = Properties().apply {
            ServerConfig::class.java.getResourceAsStream(RESOURCE_NAME)?.use(::load)
        }

        private fun envName(key: String): String =
            key.uppercase().replace('.', '_').replace('-', '_')

        private fun Properties.rawValue(key: String): String? =
            System.getenv(envName(key)) ?: getProperty(key)

        private fun Properties.intValue(key: String, default: Int): Int =
            rawValue(key)?.toIntOrNull() ?: default

        private fun Properties.longValue(key: String, default: Long): Long =
            rawValue(key)?.toLongOrNull() ?: default

        private fun Properties.booleanValue(key: String, default: Boolean): Boolean =
            rawValue(key)?.trim()?.toBooleanStrictOrNull() ?: default

        private fun Properties.stringValue(key: String, default: String): String =
            rawValue(key)?.takeIf { it.isNotBlank() } ?: default
    }
}
