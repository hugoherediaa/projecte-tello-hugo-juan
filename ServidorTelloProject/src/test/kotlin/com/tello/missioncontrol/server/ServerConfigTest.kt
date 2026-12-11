package com.tello.missioncontrol.server

import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals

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
}
