package com.tello.missioncontrol.server.simulator

import com.tello.missioncontrol.server.udp.TelloState
import kotlinx.coroutines.runBlocking
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.charset.StandardCharsets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TelloSimulatorTest {

    @Test
    fun `responde a los comandos del SDK`() = runBlocking {
        val telemetry = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val simulator = newSimulator(telemetry.localPort)
        val client = DatagramSocket()

        simulator.start()

        try {
            assertEquals("ok", command(client, simulator.localCommandPort, "command"))
            assertEquals("87", command(client, simulator.localCommandPort, "battery?"))
            assertEquals("ok", command(client, simulator.localCommandPort, "takeoff"))
            assertEquals("ok", command(client, simulator.localCommandPort, "forward 100"))
            assertEquals("ok", command(client, simulator.localCommandPort, "cw 90"))
            assertEquals("ok", command(client, simulator.localCommandPort, "land"))
            assertTrue(command(client, simulator.localCommandPort, "forward 10").startsWith("error"))
            assertTrue(command(client, simulator.localCommandPort, "noexiste").startsWith("error"))
        } finally {
            client.close()
            simulator.close()
            telemetry.close()
        }
    }

    @Test
    fun `envia telemetria tras command`() = runBlocking {
        val telemetry = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val simulator = newSimulator(telemetry.localPort)
        val client = DatagramSocket()

        simulator.start()

        try {
            assertEquals("ok", command(client, simulator.localCommandPort, "command"))

            val state = receive(telemetry)
            assertTrue(state.contains("bat:87"), state)
            assertNotNull(TelloState.parse(state))
        } finally {
            client.close()
            simulator.close()
            telemetry.close()
        }
    }

    private fun newSimulator(telemetryPort: Int): TelloSimulator = TelloSimulator(
        bindHost = "127.0.0.1",
        commandPort = 0,
        telemetryPort = telemetryPort,
        stateIntervalMs = 50,
    )

    private fun command(socket: DatagramSocket, port: Int, text: String): String {
        val bytes = text.toByteArray(StandardCharsets.US_ASCII)
        socket.send(DatagramPacket(bytes, bytes.size, InetAddress.getByName("127.0.0.1"), port))
        socket.soTimeout = 2_000
        return receive(socket)
    }

    private fun receive(socket: DatagramSocket): String {
        val buffer = ByteArray(1024)
        val packet = DatagramPacket(buffer, buffer.size)
        socket.receive(packet)
        return String(packet.data, packet.offset, packet.length, StandardCharsets.US_ASCII).trim()
    }
}
