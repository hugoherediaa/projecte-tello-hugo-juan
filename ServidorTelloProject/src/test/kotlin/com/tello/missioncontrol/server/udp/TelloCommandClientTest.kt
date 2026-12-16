package com.tello.missioncontrol.server.udp

import com.tello.missioncontrol.shared.models.ErrorCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class TelloCommandClientTest {

    @Test
    fun `ejecuta la secuencia de comandos`() = runBlocking {
        val server = FakeTelloServer().apply { start() }
        val client = TelloCommandClient(host = "127.0.0.1", port = server.port, commandDelayMs = 0)

        try {
            client.connect()
            assertEquals(87, client.battery())
            client.takeoff()
            client.send("forward 100")
            client.send("cw 90")
            client.land()
        } finally {
            client.close()
            server.close()
        }

        assertEquals(
            listOf("command", "battery?", "takeoff", "forward 100", "cw 90", "land"),
            server.received,
        )
    }

    @Test
    fun `serializa los comandos concurrentes`() = runBlocking {
        val server = FakeTelloServer(responseDelayMs = 150).apply { start() }
        val client = TelloCommandClient(host = "127.0.0.1", port = server.port, commandDelayMs = 0)

        try {
            coroutineScope {
                repeat(2) { index ->
                    launch(Dispatchers.IO) { client.send("forward ${100 + index}") }
                }
            }
        } finally {
            client.close()
            server.close()
        }

        val arrivals = server.receivedAt
        assertEquals(2, arrivals.size)
        assertTrue(
            arrivals[1] - arrivals[0] >= 100,
            "El segundo comando no espero a la respuesta del primero: $arrivals",
        )
    }

    @Test
    fun `un timeout produce COMMAND_TIMEOUT`() = runBlocking {
        val server = FakeTelloServer(response = { null }).apply { start() }
        val client = TelloCommandClient(
            host = "127.0.0.1",
            port = server.port,
            commandTimeoutMs = 200,
            commandDelayMs = 0,
        )

        try {
            val exception = assertFailsWith<TelloException> { client.send("takeoff") }
            assertEquals(ErrorCode.COMMAND_TIMEOUT, exception.code)
        } finally {
            client.close()
            server.close()
        }
    }

    @Test
    fun `ignora datagramas de otro origen mientras espera la respuesta`() = runBlocking {
        val server = FakeTelloServer(
            strayPacketBeforeResponse = byteArrayOf(0x3f, 0x68, 0x51, 0x00, 0x7f),
        ).apply { start() }
        val client = TelloCommandClient(host = "127.0.0.1", port = server.port, commandDelayMs = 0)

        try {
            client.connect()
            assertEquals(87, client.battery())
        } finally {
            client.close()
            server.close()
        }

        assertEquals(listOf("command", "battery?"), server.received)
    }

    @Test
    fun `una respuesta de error produce INVALID_COMMAND`() = runBlocking {
        val server = FakeTelloServer(response = { "error Not joystick" }).apply { start() }
        val client = TelloCommandClient(host = "127.0.0.1", port = server.port, commandDelayMs = 0)

        try {
            val exception = assertFailsWith<TelloException> { client.send("takeoff") }
            assertEquals(ErrorCode.INVALID_COMMAND, exception.code)
        } finally {
            client.close()
            server.close()
        }
    }

    @Test
    fun `una bateria no numerica produce DRONE_UNAVAILABLE`() = runBlocking {
        val server = FakeTelloServer(response = { "no-es-un-numero" }).apply { start() }
        val client = TelloCommandClient(host = "127.0.0.1", port = server.port, commandDelayMs = 0)

        try {
            val exception = assertFailsWith<TelloException> { client.battery() }
            assertEquals(ErrorCode.DRONE_UNAVAILABLE, exception.code)
        } finally {
            client.close()
            server.close()
        }
    }
}
