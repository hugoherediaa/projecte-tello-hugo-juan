package com.tello.missioncontrol.client

import java.util.Properties

data class ClientConfig(
    val serverHost: String = "127.0.0.1",
    val serverPort: Int = 5000,
    val tlsEnabled: Boolean = false,
) {
    companion object {
        private const val RESOURCE_NAME = "/client.properties"

        fun load(): ClientConfig {
            val properties = Properties().apply {
                ClientConfig::class.java.getResourceAsStream(RESOURCE_NAME)?.use(::load)
            }

            return ClientConfig(
                serverHost = properties.getProperty("server.host", "127.0.0.1"),
                serverPort = properties.getProperty("server.port", "5000").toIntOrNull() ?: 5000,
                tlsEnabled = properties.getProperty("server.tls.enabled", "false").toBoolean(),
            )
        }
    }
}