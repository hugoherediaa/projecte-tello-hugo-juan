package com.tello.missioncontrol.client

import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ClientConfigTest {

    @Test
    fun `por defecto usa tls en el puerto 5001 con el truststore local`() {
        val config = ClientConfig.from(Properties())

        assertEquals("127.0.0.1", config.serverHost)
        assertEquals(5000, config.serverPort)
        assertTrue(config.tlsEnabled)
        assertEquals(5001, config.effectivePort)
        assertEquals("config/client-truststore.p12", config.tlsTruststore)
        assertEquals("changeit", config.tlsTruststorePassword)
        assertEquals(5_000L, config.requestTimeoutMs)
        assertEquals(12_000L, config.flightTimeoutMs)
    }

    @Test
    fun `tls usa el puerto tls y el truststore configurado`() {
        val properties = Properties().apply {
            setProperty("server.tls.enabled", "true")
            setProperty("server.port", "5100")
            setProperty("server.tls.port", "5101")
            setProperty("server.tls.truststore", "client.p12")
            setProperty("server.tls.truststore.password", "cambioit")
        }

        val config = ClientConfig.from(properties)

        assertTrue(config.tlsEnabled)
        assertEquals(5101, config.effectivePort)
        assertEquals("client.p12", config.tlsTruststore)
        assertEquals("cambioit", config.tlsTruststorePassword)
    }

    @Test
    fun `lee timeouts y heartbeat`() {
        val properties = Properties().apply {
            setProperty("client.connect.timeout.ms", "1000")
            setProperty("client.request.timeout.ms", "2000")
            setProperty("client.flight.timeout.ms", "3000")
            setProperty("client.heartbeat.interval.seconds", "5")
        }

        val config = ClientConfig.from(properties)

        assertEquals(1_000, config.connectTimeoutMs)
        assertEquals(2_000L, config.requestTimeoutMs)
        assertEquals(3_000L, config.flightTimeoutMs)
        assertEquals(5L, config.heartbeatIntervalSeconds)
    }

    @Test
    fun `las variables de entorno usan el nombre en mayusculas`() {
        assertEquals("SERVER_HOST", ClientConfig.envName("server.host"))
        assertEquals("SERVER_PORT", ClientConfig.envName("server.port"))
        assertEquals("SERVER_TLS_ENABLED", ClientConfig.envName("server.tls.enabled"))
        assertEquals("SERVER_TLS_PORT", ClientConfig.envName("server.tls.port"))
        assertEquals("SERVER_TLS_TRUSTSTORE", ClientConfig.envName("server.tls.truststore"))
        assertEquals(
            "SERVER_TLS_TRUSTSTORE_PASSWORD",
            ClientConfig.envName("server.tls.truststore.password"),
        )
        assertEquals(
            "CLIENT_HEARTBEAT_INTERVAL_SECONDS",
            ClientConfig.envName("client.heartbeat.interval.seconds"),
        )
    }
}
