package com.tello.missioncontrol.server.udp

import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.charset.StandardCharsets
import kotlin.test.Test
import kotlin.test.assertEquals

class TelloTelemetryReceiverTest {

    @Test
    fun `recibe y publica la telemetria`() = runBlocking {
        val receiver = TelloTelemetryReceiver(bindPort = 0)

        try {
            receiver.start()
            val port = receiver.awaitStarted()
            sendPacket(
                port,
                "pitch:0;roll:0;yaw:0;vgx:0;vgy:0;vgz:0;templ:62;temph:64;h:120;bat:87;time:1;",
            )

            val telemetry = withTimeout(2_000) {
                receiver.telemetry.filterNotNull().first()
            }

            assertEquals(87, telemetry.batteryPercent)
            assertEquals(120, telemetry.heightCm)
            assertEquals(63.0, telemetry.temperatureC)
        } finally {
            receiver.close()
        }
    }

    @Test
    fun `ignora paquetes invalidos y sigue recibiendo`() = runBlocking {
        val receiver = TelloTelemetryReceiver(bindPort = 0)

        try {
            receiver.start()
            val port = receiver.awaitStarted()
            sendPacket(port, "basura")
            sendPacket(port, "bat:50;h:10;")

            val telemetry = withTimeout(2_000) {
                receiver.telemetry.filterNotNull().first()
            }

            assertEquals(50, telemetry.batteryPercent)
            assertEquals(10, telemetry.heightCm)
        } finally {
            receiver.close()
        }
    }

    private fun sendPacket(port: Int, text: String) {
        DatagramSocket().use { socket ->
            val bytes = text.toByteArray(StandardCharsets.US_ASCII)
            socket.send(DatagramPacket(bytes, bytes.size, InetAddress.getByName("127.0.0.1"), port))
        }
    }
}
