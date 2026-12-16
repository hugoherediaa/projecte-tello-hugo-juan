package com.tello.missioncontrol.server.simulator

import com.tello.missioncontrol.server.udp.FakeTelloServer
import kotlinx.coroutines.runBlocking
import java.net.DatagramSocket
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DroneModeDetectorTest {

    @Test
    fun `detecta un dron que responde`() = runBlocking {
        val server = FakeTelloServer().apply { start() }

        try {
            val detector = DroneModeDetector(
                host = "127.0.0.1",
                port = server.port,
                timeoutMs = 1_000,
            )

            assertTrue(detector.isDroneAvailable())
            assertEquals(listOf("command"), server.received)
        } finally {
            server.close()
        }
    }

    @Test
    fun `ignora un paquete ajeno durante la deteccion`() = runBlocking {
        val server = FakeTelloServer(
            strayPacketBeforeResponse = "basura".toByteArray(),
        ).apply { start() }

        try {
            val detector = DroneModeDetector(
                host = "127.0.0.1",
                port = server.port,
                timeoutMs = 1_000,
            )

            assertTrue(detector.isDroneAvailable())
        } finally {
            server.close()
        }
    }

    @Test
    fun `sin dron devuelve false`() = runBlocking {
        val freePort = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val detector = DroneModeDetector(
            host = "127.0.0.1",
            port = freePort,
            timeoutMs = 300,
        )

        assertFalse(detector.isDroneAvailable())
    }
}
