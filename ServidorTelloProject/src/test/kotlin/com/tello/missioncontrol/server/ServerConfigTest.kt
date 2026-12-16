package com.tello.missioncontrol.server

import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ServerConfigTest {

    @Test
    fun `por defecto difunde telemetria cada 500 ms`() {
        val config = ServerConfig.from(Properties())

        assertEquals(500, config.telemetryBroadcastIntervalMs)
    }

    @Test
    fun `lee el intervalo de difusion de telemetria`() {
        val properties = Properties().apply {
            setProperty("telemetry.broadcast.interval.ms", "250")
        }

        val config = ServerConfig.from(properties)

        assertEquals(250, config.telemetryBroadcastIntervalMs)
    }

    @Test
    fun `valores por defecto de la api`() {
        val config = ServerConfig()

        assertTrue(config.apiEnabled)
        assertEquals("127.0.0.1", config.apiHost)
        assertEquals(8080, config.apiPort)
        assertEquals(200, config.apiHistoryMaxEntries)
        assertEquals(50, config.apiHistoryDefaultLimit)
        assertEquals(200, config.apiHistoryMaxLimit)
        assertEquals(5_000L, config.apiTelemetryMaxAgeMs)
        assertTrue(config.droneEnabled)
    }

    @Test
    fun `los valores por defecto tls son coherentes con el servidor`() {
        val config = ServerConfig.from(Properties())

        assertTrue(config.tlsEnabled)
        assertEquals(5001, config.tlsPort)
        assertEquals("config/tello-keystore.p12", config.tlsKeystorePath)
        assertEquals("changeit", config.tlsKeystorePassword)
        assertTrue(config.droneEnabled)
        assertEquals("auto", config.telloMode)
    }

    @Test
    fun `la configuracion por defecto es valida`() {
        ServerConfig().validate()
    }

    @Test
    fun `un host vacio no es valido`() {
        assertFailsWith<IllegalArgumentException> {
            ServerConfig().copy(apiHost = "   ").validate()
        }
    }

    @Test
    fun `el puerto debe estar en rango`() {
        assertFailsWith<IllegalArgumentException> {
            ServerConfig().copy(apiPort = -1).validate()
        }
        assertFailsWith<IllegalArgumentException> {
            ServerConfig().copy(apiPort = 65_536).validate()
        }

        ServerConfig().copy(apiPort = 0).validate()
        ServerConfig().copy(apiPort = 65_535).validate()
    }

    @Test
    fun `el historial debe ser positivo y coherente`() {
        assertFailsWith<IllegalArgumentException> {
            ServerConfig().copy(apiHistoryMaxEntries = 0).validate()
        }
        assertFailsWith<IllegalArgumentException> {
            ServerConfig().copy(apiHistoryMaxLimit = 0).validate()
        }
        assertFailsWith<IllegalArgumentException> {
            ServerConfig().copy(apiHistoryDefaultLimit = 0).validate()
        }
        assertFailsWith<IllegalArgumentException> {
            ServerConfig()
                .copy(apiHistoryDefaultLimit = 201, apiHistoryMaxLimit = 200)
                .validate()
        }

        ServerConfig()
            .copy(apiHistoryDefaultLimit = 200, apiHistoryMaxLimit = 200)
            .validate()
    }

    @Test
    fun `la antiguedad de telemetria debe ser positiva`() {
        assertFailsWith<IllegalArgumentException> {
            ServerConfig().copy(apiTelemetryMaxAgeMs = 0L).validate()
        }
        assertFailsWith<IllegalArgumentException> {
            ServerConfig().copy(apiTelemetryMaxAgeMs = -1L).validate()
        }
    }
}
