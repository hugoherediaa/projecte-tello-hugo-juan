package com.tello.missioncontrol.server.simulator

import com.tello.missioncontrol.server.ServerConfig
import com.tello.missioncontrol.server.udp.FakeTelloServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.charset.StandardCharsets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

class DroneRuntimeTest {

    @Test
    fun `parsea los modos`() {
        assertEquals(DroneMode.AUTO, DroneMode.parse("auto"))
        assertEquals(DroneMode.REAL, DroneMode.parse(" REAL "))
        assertEquals(DroneMode.SIMULATOR, DroneMode.parse("simulator"))
        assertFailsWith<IllegalArgumentException> { DroneMode.parse("otro") }
    }

    @Test
    fun `modo real conecta con el dron`() {
        runBlocking {
            val server = FakeTelloServer().apply { start() }
            val runtime = DroneRuntime(
                ServerConfig(
                    telloMode = "real",
                    telloHost = "127.0.0.1",
                    telloCommandPort = server.port,
                    telloTelemetryPort = freeUdpPort(),
                ),
            )

            try {
                runtime.start()

                assertEquals(DroneMode.REAL, runtime.mode)
                assertEquals(listOf("command"), server.received)
                assertNotNull(runtime.drone)
            } finally {
                runtime.close()
                server.close()
            }
        }
    }

    @Test
    fun `modo auto sin dron arranca el simulador`() = runBlocking {
        val (commandPort, telemetryPort) = freeUdpPorts(2)
        val runtime = DroneRuntime(
            ServerConfig(
                telloMode = "auto",
                telloHost = "127.0.0.1",
                telloCommandPort = commandPort,
                telloTelemetryPort = telemetryPort,
                telloDetectionTimeoutMs = 300,
                simulatorReadyTimeoutMs = 30_000,
                simulatorStateIntervalMs = 100,
            ),
        )

        try {
            runtime.start()

            assertEquals(DroneMode.SIMULATOR, runtime.mode)

            val client = DatagramSocket()
            try {
                assertEquals("ok", command(client, commandPort, "command"))
            } finally {
                client.close()
            }
        } finally {
            runtime.close()
        }
    }

    @Test
    fun `close cancela el scope compartido`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val runtime = DroneRuntime(ServerConfig(), scope)

        runtime.close()

        assertFalse(scope.isActive)
    }

    private fun freeUdpPort(): Int =
        DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { it.localPort }

    private fun freeUdpPorts(count: Int): List<Int> {
        val sockets = (1..count).map { DatagramSocket(0, InetAddress.getByName("127.0.0.1")) }
        val ports = sockets.map { it.localPort }
        sockets.forEach { it.close() }
        return ports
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
