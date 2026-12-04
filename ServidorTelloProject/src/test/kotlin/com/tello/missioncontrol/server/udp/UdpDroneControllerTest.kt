package com.tello.missioncontrol.server.udp

import com.tello.missioncontrol.shared.models.ErrorCode
import com.tello.missioncontrol.shared.models.FlightCommand
import com.tello.missioncontrol.shared.models.FlightOrder
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UdpDroneControllerTest {

    @Test
    fun `ejecuta una orden y devuelve el resultado`() = runBlocking {
        val server = FakeTelloServer().apply { start() }
        val controller = newController(server)

        try {
            controller.connect()
            val result = controller.execute(FlightOrder("turno", FlightCommand.FORWARD, 100))

            assertTrue(result.accepted)
            assertEquals("ok", result.droneResponse)
            assertEquals(listOf("command", "forward 100"), server.received)
        } finally {
            controller.close()
            server.close()
        }
    }

    @Test
    fun `mapea las ordenes de movimiento y giro`() = runBlocking {
        val server = FakeTelloServer().apply { start() }
        val controller = newController(server)

        try {
            controller.connect()
            controller.execute(FlightOrder("turno", FlightCommand.UP, 50))
            controller.execute(FlightOrder("turno", FlightCommand.LEFT, 30))
            controller.execute(FlightOrder("turno", FlightCommand.CCW, 90))

            assertEquals(
                listOf("command", "up 50", "left 30", "ccw 90"),
                server.received,
            )
        } finally {
            controller.close()
            server.close()
        }
    }

    @Test
    fun `rechaza distancias fuera de rango sin enviar nada`() = runBlocking {
        val server = FakeTelloServer().apply { start() }
        val controller = newController(server)

        try {
            controller.connect()
            val result = controller.execute(FlightOrder("turno", FlightCommand.FORWARD, 10))

            assertFalse(result.accepted)
            assertEquals(ErrorCode.INVALID_COMMAND, result.error?.code)
            assertEquals(listOf("command"), server.received)
        } finally {
            controller.close()
            server.close()
        }
    }

    @Test
    fun `takeoff no admite value`() = runBlocking {
        val server = FakeTelloServer().apply { start() }
        val controller = newController(server)

        try {
            controller.connect()
            val result = controller.execute(FlightOrder("turno", FlightCommand.TAKEOFF, 10))

            assertFalse(result.accepted)
            assertEquals(ErrorCode.INVALID_COMMAND, result.error?.code)
            assertEquals(listOf("command"), server.received)
        } finally {
            controller.close()
            server.close()
        }
    }

    @Test
    fun `traduce el timeout del dron a COMMAND_TIMEOUT`() = runBlocking {
        val server = FakeTelloServer(
            response = { command -> if (command == "command") "ok" else null },
        ).apply { start() }
        val controller = newController(server, commandTimeoutMs = 200)

        try {
            controller.connect()
            val result = controller.execute(FlightOrder("turno", FlightCommand.TAKEOFF))

            assertFalse(result.accepted)
            assertEquals(ErrorCode.COMMAND_TIMEOUT, result.error?.code)
        } finally {
            controller.close()
            server.close()
        }
    }

    private fun newController(
        server: FakeTelloServer,
        commandTimeoutMs: Int = TelloCommandClient.DEFAULT_COMMAND_TIMEOUT_MS,
    ): UdpDroneController = UdpDroneController(
        host = "127.0.0.1",
        commandPort = server.port,
        telemetryPort = 0,
        commandTimeoutMs = commandTimeoutMs,
        commandDelayMs = 0,
    )
}
