package com.tello.missioncontrol.client

import com.tello.missioncontrol.shared.models.Credentials
import com.tello.missioncontrol.shared.models.FlightCommand
import com.tello.missioncontrol.shared.models.FlightOrder
import com.tello.missioncontrol.shared.models.Telemetry
import com.tello.missioncontrol.shared.protocol.MessageType
import com.tello.missioncontrol.shared.protocol.ProtocolMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Comprueba que el cliente consume los modelos de :shared sin duplicarlos.
 *
 * Fase 1: no hay red todavia, pero estos tests fallan si el contrato compartido
 * deja de ser visible o cambia de forma incompatible.
 */
class SharedModelsTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `los modelos compartidos se pueden importar y usar`() {
        val credentials = Credentials(username = "juan", password = "secreto")

        assertEquals("juan", credentials.username)
        assertTrue(credentials.toString().contains("password=***"))
    }

    @Test
    fun `una orden de vuelo hace round-trip por JSON`() {
        val order = FlightOrder(turnToken = "turn-1", command = FlightCommand.TAKEOFF)

        val encoded = json.encodeToString(FlightOrder.serializer(), order)
        val decoded = json.decodeFromString(FlightOrder.serializer(), encoded)

        assertEquals(order, decoded)
    }

    @Test
    fun `la telemetria hace round-trip por JSON`() {
        val telemetry = Telemetry(
            batteryPercent = 87,
            heightCm = 120,
            temperatureC = 42.5,
            speedCmS = 30.0,
            capturedAtEpochMs = 1_700_000_000_000L,
        )

        val encoded = json.encodeToString(Telemetry.serializer(), telemetry)
        val decoded = json.decodeFromString(Telemetry.serializer(), encoded)

        assertEquals(telemetry, decoded)
    }

    @Test
    fun `el sobre del protocolo conserva tipo y requestId`() {
        val message = ProtocolMessage(
            type = MessageType.FLIGHT_ORDER,
            requestId = "req-1",
            payload = JsonObject(mapOf("command" to JsonPrimitive("TAKEOFF"))),
        )

        val encoded = json.encodeToString(ProtocolMessage.serializer(), message)
        val decoded = json.decodeFromString(ProtocolMessage.serializer(), encoded)

        assertEquals(MessageType.FLIGHT_ORDER, decoded.type)
        assertEquals("req-1", decoded.requestId)
        assertEquals(message.payload, decoded.payload)
    }

    @Test
    fun `el catalogo de mensajes cubre los tipos del protocolo`() {
        val expected = setOf(
            "AUTH_LOGIN",
            "AUTH_OK",
            "QUEUE_JOIN",
            "QUEUE_LEAVE",
            "QUEUE_STATUS",
            "QUEUE_UPDATE",
            "TURN_GRANTED",
            "TURN_ENDED",
            "TURN_RELEASE",
            "FLIGHT_ORDER",
            "FLIGHT_RESULT",
            "TELEMETRY",
            "PING",
            "PONG",
            "ERROR",
        )

        assertEquals(expected, MessageType.entries.map { it.name }.toSet())
    }
}
