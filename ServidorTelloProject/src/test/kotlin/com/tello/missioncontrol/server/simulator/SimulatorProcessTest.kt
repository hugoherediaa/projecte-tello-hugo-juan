package com.tello.missioncontrol.server.simulator

import kotlinx.coroutines.runBlocking
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.charset.StandardCharsets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SimulatorProcessTest {

    @Test
    fun `arranca captura la salida y se cierra`() = runBlocking {
        val telemetry = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val simulator = SimulatorProcess(
            host = "127.0.0.1",
            commandPort = 0,
            telemetryPort = telemetry.localPort,
            stateIntervalMs = 100,
            readyTimeoutMs = 30_000,
        )

        try {
            simulator.start()
            assertTrue(simulator.isRunning)
            assertTrue(simulator.actualCommandPort > 0)

            val client = DatagramSocket()
            try {
                assertEquals("ok", command(client, simulator.actualCommandPort, "command"))
                assertEquals("87", command(client, simulator.actualCommandPort, "battery?"))
            } finally {
                client.close()
            }
        } finally {
            simulator.close()
            telemetry.close()
        }

        assertFalse(simulator.isRunning)
    }

    private fun command(socket: DatagramSocket, port: Int, text: String): String {
        val bytes = text.toByteArray(StandardCharsets.US_ASCII)
        socket.send(DatagramPacket(bytes, bytes.size, InetAddress.getByName("127.0.0.1"), port))
        socket.soTimeout = 5_000

        val buffer = ByteArray(1024)
        val packet = DatagramPacket(buffer, buffer.size)
        socket.receive(packet)
        return String(packet.data, packet.offset, packet.length, StandardCharsets.US_ASCII).trim()
    }
}
