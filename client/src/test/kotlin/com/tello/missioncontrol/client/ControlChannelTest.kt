package com.tello.missioncontrol.client

import com.tello.missioncontrol.client.tcp.ControlChannel
import com.tello.missioncontrol.shared.protocol.MessageType
import com.tello.missioncontrol.shared.protocol.ProtocolMessage
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.ServerSocket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse

class ControlChannelTest {

    @Test
    fun `ping recibe pong`() = runBlocking {
        val server = ScriptedServer { message ->
            if (message.type == MessageType.PING) {
                ProtocolMessage(type = MessageType.PONG, requestId = message.requestId)
            } else {
                null
            }
        }.start()

        val channel = ControlChannel(config(server.port))

        try {
            channel.connect()
            val response = channel.request(MessageType.PING, timeoutMs = 2_000)

            assertEquals(MessageType.PONG, response.type)
            assertEquals(listOf(MessageType.PING), server.received.map { it.type })
        } finally {
            channel.close()
            server.close()
        }
    }

    @Test
    fun `el cierre remoto detiene el canal`() = runBlocking {
        val server = ScriptedServer { null }.start()
        val channel = ControlChannel(config(server.port))

        try {
            channel.connect()
            server.close()

            withTimeout(2_000) { channel.awaitClosed() }
            assertFalse(channel.isConnected)
        } finally {
            channel.close()
            server.close()
        }
    }

    @Test
    fun `conectar a un puerto cerrado falla`() {
        val port = ServerSocket(0).use { it.localPort }
        val channel = ControlChannel(config(port))

        assertFails {
            runBlocking { channel.connect() }
        }
    }

    private fun config(port: Int): ClientConfig = ClientConfig(
        serverHost = "127.0.0.1",
        serverPort = port,
        tlsEnabled = false,
        requestTimeoutMs = 2_000,
        flightTimeoutMs = 4_000,
        heartbeatIntervalSeconds = 30,
    )
}
