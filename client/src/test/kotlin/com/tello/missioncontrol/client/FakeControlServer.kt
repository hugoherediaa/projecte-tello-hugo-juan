package com.tello.missioncontrol.client

import com.tello.missioncontrol.shared.models.AuthResult
import com.tello.missioncontrol.shared.models.Credentials
import com.tello.missioncontrol.shared.models.ErrorCode
import com.tello.missioncontrol.shared.models.FlightCommand
import com.tello.missioncontrol.shared.models.FlightOrder
import com.tello.missioncontrol.shared.models.FlightResult
import com.tello.missioncontrol.shared.models.ParticipantState
import com.tello.missioncontrol.shared.models.ServerError
import com.tello.missioncontrol.shared.models.SessionState
import com.tello.missioncontrol.shared.models.SessionToken
import com.tello.missioncontrol.shared.models.Telemetry
import com.tello.missioncontrol.shared.models.TurnToken
import com.tello.missioncontrol.shared.protocol.ErrorPayload
import com.tello.missioncontrol.shared.protocol.MessageType
import com.tello.missioncontrol.shared.protocol.ProtocolCodec
import com.tello.missioncontrol.shared.protocol.ProtocolMessage
import com.tello.missioncontrol.shared.protocol.QueueUpdatePayload
import com.tello.missioncontrol.shared.protocol.TelemetryPayload
import com.tello.missioncontrol.shared.protocol.TurnEndedPayload
import com.tello.missioncontrol.shared.protocol.TurnGrantedPayload
import com.tello.missioncontrol.shared.protocol.TurnReleasePayload
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Servidor falso que implementa el flujo del cliente: login, cola, concesion
 * de turno, ordenes de vuelo, liberacion, PING, errores basicos y difusion
 * periodica de telemetria a las sesiones autenticadas.
 *
 * Se usa en los tests de integracion y en la tarea `:client:fakeServer` para
 * probar la CLI manualmente.
 */
class FakeControlServer(
    private val bindPort: Int = 0,
    private val username: String = "juan",
    private val password: String = "secreto",
    private val turnDelayMs: Long = 50,
    private val autoGrantTurn: Boolean = true,
    private val echoReleaseRequestId: Boolean = true,
    private val telemetryIntervalMs: Long = 500,
    private val telemetrySource: () -> Telemetry = ::defaultTelemetry,
) : AutoCloseable {

    private val serverSocket = ServerSocket(bindPort, 50, InetAddress.getByName("127.0.0.1"))
    private val running = AtomicBoolean(false)
    private val connections = CopyOnWriteArrayList<Connection>()

    val port: Int
        get() = serverSocket.localPort

    val received = CopyOnWriteArrayList<ProtocolMessage>()

    fun start(): FakeControlServer {
        if (!running.compareAndSet(false, true)) {
            return this
        }
        Thread({ acceptLoop() }, "fake-control-accept").apply {
            isDaemon = true
            start()
        }
        if (telemetryIntervalMs > 0) {
            Thread({ telemetryLoop() }, "fake-control-telemetry").apply {
                isDaemon = true
                start()
            }
        }
        return this
    }

    private fun telemetryLoop() {
        while (running.get()) {
            try {
                Thread.sleep(telemetryIntervalMs)
            } catch (exception: InterruptedException) {
                return
            }

            if (!running.get()) {
                return
            }

            val telemetry = telemetrySource()
            connections
                .filter { connection -> connection.isAuthenticated() }
                .forEach { connection -> connection.sendTelemetry(telemetry) }
        }
    }

    private fun acceptLoop() {
        while (running.get()) {
            val socket = try {
                serverSocket.accept()
            } catch (exception: IOException) {
                break
            }

            val connection = Connection(socket)
            connections += connection
            connection.start()
        }
    }

    private inner class Connection(
        private val socket: Socket,
    ) : Thread("fake-control-client") {

        private val writeLock = Any()
        private var writer: BufferedWriter? = null

        private var authenticated = false
        private var state = ParticipantState.OBSERVING
        private var queuePosition: Int? = null
        private var turnToken: String? = null

        init {
            isDaemon = true
        }

        override fun run() {
            runCatching {
                socket.use {
                    val reader = BufferedReader(
                        InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8),
                    )
                    writer = BufferedWriter(
                        OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8),
                    )

                    while (true) {
                        val line = reader.readLine() ?: break
                        val message = ProtocolCodec.decode(line)
                        received += message
                        handle(message)
                    }
                }
            }
            connections.remove(this)
        }

        fun closeConnection() {
            runCatching { socket.close() }
        }

        fun isAuthenticated(): Boolean = authenticated

        fun sendTelemetry(telemetry: Telemetry) {
            send(
                ProtocolMessage(
                    type = MessageType.TELEMETRY,
                    requestId = null,
                    payload = ProtocolCodec.encodePayload(TelemetryPayload(telemetry)),
                ),
            )
        }

        private fun handle(message: ProtocolMessage) {
            when (message.type) {
                MessageType.AUTH_LOGIN -> handleLogin(message)
                MessageType.QUEUE_JOIN -> handleJoin(message)
                MessageType.QUEUE_LEAVE -> handleLeave(message)
                MessageType.QUEUE_STATUS -> handleStatus(message)
                MessageType.TURN_RELEASE -> handleRelease(message)
                MessageType.FLIGHT_ORDER -> handleOrder(message)
                MessageType.PING -> send(
                    ProtocolMessage(type = MessageType.PONG, requestId = message.requestId),
                )
                else -> sendError(
                    code = ErrorCode.UNSUPPORTED_TYPE,
                    text = "Tipo no soportado en esta direccion.",
                    requestId = message.requestId,
                )
            }
        }

        private fun handleLogin(message: ProtocolMessage) {
            val credentials = ProtocolCodec.decodePayload<Credentials>(message)

            if (credentials.username != username || credentials.password != password) {
                sendError(
                    code = ErrorCode.INVALID_CREDENTIALS,
                    text = "Usuario o contrasena incorrectos.",
                    requestId = message.requestId,
                )
                return
            }

            authenticated = true
            state = ParticipantState.OBSERVING
            queuePosition = null

            val now = System.currentTimeMillis()
            val token = SessionToken(
                value = UUID.randomUUID().toString(),
                username = username,
                issuedAtEpochMs = now,
                expiresAtEpochMs = now + SESSION_TTL_MS,
            )

            send(
                ProtocolMessage(
                    type = MessageType.AUTH_OK,
                    requestId = message.requestId,
                    payload = ProtocolCodec.encodePayload(AuthResult(username, token)),
                ),
            )
        }

        private fun handleJoin(message: ProtocolMessage) {
            if (!authenticated) {
                sendError(ErrorCode.UNAUTHENTICATED, "Inicia sesion primero.", message.requestId)
                return
            }

            state = ParticipantState.WAITING
            queuePosition = 1
            sendQueueUpdate(message.requestId)

            if (autoGrantTurn) {
                Thread({
                    try {
                        Thread.sleep(turnDelayMs)
                    } catch (exception: InterruptedException) {
                        return@Thread
                    }
                    grantTurn()
                }, "fake-control-turn").apply {
                    isDaemon = true
                    start()
                }
            }
        }

        private fun handleLeave(message: ProtocolMessage) {
            state = ParticipantState.OBSERVING
            queuePosition = null
            sendQueueUpdate(message.requestId)
        }

        private fun handleStatus(message: ProtocolMessage) {
            sendQueueUpdate(message.requestId)
        }

        private fun handleRelease(message: ProtocolMessage) {
            val release = ProtocolCodec.decodePayload<TurnReleasePayload>(message)

            if (turnToken == null || release.turnToken != turnToken) {
                sendError(ErrorCode.INVALID_TOKEN, "Token de turno invalido.", message.requestId)
                return
            }

            turnToken = null
            state = ParticipantState.OBSERVING
            queuePosition = null

            send(
                ProtocolMessage(
                    type = MessageType.TURN_ENDED,
                    requestId = if (echoReleaseRequestId) message.requestId else null,
                    payload = ProtocolCodec.encodePayload(
                        TurnEndedPayload(reason = com.tello.missioncontrol.shared.protocol.TurnEndReason.RELEASED),
                    ),
                ),
            )
        }

        private fun handleOrder(message: ProtocolMessage) {
            if (!authenticated) {
                sendError(ErrorCode.UNAUTHENTICATED, "Inicia sesion primero.", message.requestId)
                return
            }

            val order = ProtocolCodec.decodePayload<FlightOrder>(message)

            if (turnToken == null || order.turnToken != turnToken) {
                sendError(
                    ErrorCode.NOT_YOUR_TURN,
                    "Solo el piloto activo puede enviar ordenes.",
                    message.requestId,
                )
                return
            }

            send(
                ProtocolMessage(
                    type = MessageType.FLIGHT_RESULT,
                    requestId = message.requestId,
                    payload = ProtocolCodec.encodePayload(
                        FlightResult(
                            accepted = true,
                            command = order.command,
                            droneResponse = "ok",
                            error = null,
                            executedAtEpochMs = System.currentTimeMillis(),
                        ),
                    ),
                ),
            )
        }

        private fun grantTurn() {
            if (!running.get() || socket.isClosed || !authenticated) {
                return
            }

            val now = System.currentTimeMillis()
            val token = TurnToken(
                value = UUID.randomUUID().toString(),
                username = username,
                issuedAtEpochMs = now,
                expiresAtEpochMs = now + TURN_DURATION_MS,
                sessionSeconds = 60,
            )

            turnToken = token.value
            state = ParticipantState.PILOTING
            queuePosition = null

            send(
                ProtocolMessage(
                    type = MessageType.TURN_GRANTED,
                    requestId = null,
                    payload = ProtocolCodec.encodePayload(TurnGrantedPayload(token)),
                ),
            )
        }

        private fun sendQueueUpdate(requestId: String?) {
            val session = SessionState(
                username = username,
                state = state,
                queuePosition = queuePosition,
                estimatedWaitSeconds = if (state == ParticipantState.WAITING) 60 else null,
                sessionSecondsRemaining = if (state == ParticipantState.PILOTING) 60 else null,
            )

            send(
                ProtocolMessage(
                    type = MessageType.QUEUE_UPDATE,
                    requestId = requestId,
                    payload = ProtocolCodec.encodePayload(QueueUpdatePayload(session)),
                ),
            )
        }

        private fun sendError(code: ErrorCode, text: String, requestId: String?) {
            send(
                ProtocolMessage(
                    type = MessageType.ERROR,
                    requestId = requestId,
                    payload = ProtocolCodec.encodePayload(
                        ErrorPayload(ServerError(code = code, message = text)),
                    ),
                ),
            )
        }

        private fun send(message: ProtocolMessage) {
            val output = writer ?: return
            synchronized(writeLock) {
                runCatching {
                    output.write(ProtocolCodec.encode(message))
                    output.write("\n")
                    output.flush()
                }
            }
        }
    }

    override fun close() {
        if (!running.compareAndSet(true, false)) {
            return
        }

        runCatching { serverSocket.close() }
        connections.forEach { connection -> connection.closeConnection() }
        connections.clear()
    }

    private companion object {
        private const val SESSION_TTL_MS = 28_800_000L
        private const val TURN_DURATION_MS = 60_000L
    }
}

/** Telemetria sintetica que cambia con el tiempo para ver la CLI en movimiento. */
private fun defaultTelemetry(): Telemetry {
    val now = System.currentTimeMillis()
    val tick = ((now / 1_000L) % 10L).toInt()

    return Telemetry(
        batteryPercent = 82 - tick,
        heightCm = 100 + tick * 10,
        temperatureC = 61.5,
        speedCmS = 12.0,
        capturedAtEpochMs = now,
    )
}
