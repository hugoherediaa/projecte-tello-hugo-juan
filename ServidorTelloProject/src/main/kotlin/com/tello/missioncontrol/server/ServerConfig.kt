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
    val apiHost: String = "0.0.0.0",
    val apiPort: Int = 8080,
    val apiTelemetryMaxAgeMs: Long = 5_000L,
    val droneEnabled: Boolean = false,
    val telloHost: String = "192.168.10.1",
    val telloCommandPort: Int = 8889,
    val telloTelemetryPort: Int = 8890,
    val telloMode: String = "auto",
    val telloDetectionTimeoutMs: Int = 1_500,
    val simulatorHost: String = "127.0.0.1",
    val simulatorReadyTimeoutMs: Int = 10_000,
    val simulatorStateIntervalMs: Int = 500,
    val simulatorInitialBattery: Int = 87,
    val turnDurationSeconds: Int = 60,
    val sessionTokenTtlSeconds: Long = 28_800,
    val maxLoginAttempts: Int = 3,
    val plainTcpEnabled: Boolean = false,
    val tlsEnabled: Boolean = true,
    val tlsKeystorePath: String = "config/tello-keystore.p12",
    val tlsKeystoreType: String = "PKCS12",
) {
    companion object {
        private const val RESOURCE_NAME = "/server.properties"

        fun load(): ServerConfig {
            val properties = loadProperties()

            return ServerConfig(
                tcpHost = properties.stringValue("server.tcp.host", "0.0.0.0"),
                tcpPort = properties.intValue("server.tcp.port", 5000),
                tcpIdleTimeoutSeconds = properties.intValue("server.tcp.idle.timeout.seconds", 45),
                tlsPort = properties.intValue("server.tls.port", 5001),
                apiHost = properties.stringValue("server.api.host", "0.0.0.0"),
                apiPort = properties.intValue("server.api.port", 8080),
                apiTelemetryMaxAgeMs = properties.longValue(
                    "server.api.telemetry.max.age.ms",
                    5_000L,
                ),
                droneEnabled = properties.booleanValue("server.drone.enabled", false),
                telloHost = properties.stringValue("tello.host", "192.168.10.1"),
                telloCommandPort = properties.intValue("tello.command.port", 8889),
                telloTelemetryPort = properties.intValue("tello.telemetry.port", 8890),
                telloMode = properties.stringValue("tello.mode", "auto"),
                telloDetectionTimeoutMs = properties.intValue("tello.detection.timeout.ms", 1_500),
                simulatorHost = properties.stringValue("simulator.host", "127.0.0.1"),
                simulatorReadyTimeoutMs = properties.intValue("simulator.ready.timeout.ms", 10_000),
                simulatorStateIntervalMs = properties.intValue("simulator.state.interval.ms", 500),
                simulatorInitialBattery = properties.intValue("simulator.initial.battery", 87),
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
            )
        }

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
