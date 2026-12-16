package com.tello.missioncontrol.client

import java.util.Properties

/**
 * Configuracion de conexion del cliente.
 *
 * Los valores se leen de `client.properties` y pueden sobrescribirse con
 * variables de entorno equivalentes. Por ejemplo, `server.host` se puede
 * sobrescribir con `SERVER_HOST` y `server.tls.truststore` con
 * `SERVER_TLS_TRUSTSTORE`. El puerto efectivo depende de si TLS esta activo:
 * `server.tls.port` o `server.port`.
 */
data class ClientConfig(
    val serverHost: String = "127.0.0.1",
    val serverPort: Int = 5000,
    val tlsEnabled: Boolean = true,
    val tlsPort: Int = 5001,
    val tlsTruststore: String? = "config/client-truststore.p12",
    val tlsTruststorePassword: String? = "changeit",
    val connectTimeoutMs: Int = 5_000,
    val requestTimeoutMs: Long = 5_000,
    val flightTimeoutMs: Long = 12_000,
    val heartbeatIntervalSeconds: Long = 15,
) {
    /** Puerto al que se conecta el cliente segun el modo TLS. */
    val effectivePort: Int
        get() = if (tlsEnabled) tlsPort else serverPort

    companion object {
        private const val RESOURCE_NAME = "/client.properties"

        fun load(): ClientConfig {
            val properties = Properties().apply {
                ClientConfig::class.java.getResourceAsStream(RESOURCE_NAME)?.use(::load)
            }

            return from(properties)
        }

        internal fun from(properties: Properties): ClientConfig = ClientConfig(
            serverHost = properties.stringValue("server.host", "127.0.0.1"),
            serverPort = properties.intValue("server.port", 5000),
            tlsEnabled = properties.booleanValue("server.tls.enabled", true),
            tlsPort = properties.intValue("server.tls.port", 5001),
            tlsTruststore = properties.optionalStringValue(
                "server.tls.truststore",
                "config/client-truststore.p12",
            ),
            tlsTruststorePassword = properties.optionalStringValue(
                "server.tls.truststore.password",
                "changeit",
            ),
            connectTimeoutMs = properties.intValue("client.connect.timeout.ms", 5_000),
            requestTimeoutMs = properties.longValue("client.request.timeout.ms", 5_000L),
            flightTimeoutMs = properties.longValue("client.flight.timeout.ms", 12_000L),
            heartbeatIntervalSeconds = properties.longValue("client.heartbeat.interval.seconds", 15L),
        )

        private fun Properties.rawValue(key: String): String? {
            val value = System.getenv(envName(key)) ?: getProperty(key) ?: return null
            return value.trim().takeIf { it.isNotEmpty() }
        }

        /** `server.tls.port` se puede sobrescribir con `SERVER_TLS_PORT`. */
        internal fun envName(key: String): String =
            key.uppercase().replace('.', '_').replace('-', '_')

        private fun Properties.intValue(key: String, default: Int): Int =
            rawValue(key)?.toIntOrNull() ?: default

        private fun Properties.longValue(key: String, default: Long): Long =
            rawValue(key)?.toLongOrNull() ?: default

        private fun Properties.booleanValue(key: String, default: Boolean): Boolean =
            rawValue(key)?.toBooleanStrictOrNull() ?: default

        private fun Properties.stringValue(key: String, default: String): String =
            rawValue(key) ?: default

        private fun Properties.optionalStringValue(key: String, default: String?): String? =
            rawValue(key) ?: default
    }
}
