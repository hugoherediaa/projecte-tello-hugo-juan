package com.tello.missioncontrol.server.udp

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketAddress
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.util.Collections

/**
 * Servidor UDP que imita al Tello en los tests.
 *
 * [response] devuelve el cuerpo de la respuesta o null para no contestar (caso
 * de timeout). [responseDelayMs] retrasa la respuesta para comprobar que el
 * cliente serializa los comandos.
 */
class FakeTelloServer(
    private val response: (String) -> String? = { command ->
        if (command == "battery?") "87" else "ok"
    },
    private val responseDelayMs: Long = 0,
) : Closeable {

    private val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    private val _received = Collections.synchronizedList(mutableListOf<String>())
    val received: List<String> get() = _received.toList()

    private val _receivedAt = Collections.synchronizedList(mutableListOf<Long>())
    val receivedAt: List<Long> get() = _receivedAt.toList()

    val port: Int get() = socket.localPort

    fun start() {
        job = scope.launch { loop() }
    }

    private suspend fun loop() {
        val buffer = ByteArray(1024)

        while (currentCoroutineContext().isActive) {
            val packet = DatagramPacket(buffer, buffer.size)

            try {
                socket.receive(packet)
            } catch (_: SocketException) {
                break
            }

            val command = String(packet.data, packet.offset, packet.length, StandardCharsets.US_ASCII).trim()
            val address = packet.socketAddress

            _received.add(command)
            _receivedAt.add(System.currentTimeMillis())

            scope.launch { respond(command, address) }
        }
    }

    private suspend fun respond(command: String, address: SocketAddress) {
        val body = response(command) ?: return
        if (responseDelayMs > 0) delay(responseDelayMs)

        val bytes = body.toByteArray(StandardCharsets.US_ASCII)
        socket.send(DatagramPacket(bytes, bytes.size, address))
    }

    override fun close() {
        socket.close()
        job?.cancel()
        scope.cancel()
    }
}
