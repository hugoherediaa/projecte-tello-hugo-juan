package com.tello.missioncontrol.client

import com.tello.missioncontrol.shared.protocol.ProtocolCodec
import com.tello.missioncontrol.shared.protocol.ProtocolMessage
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Servidor TCP minimo para tests de servicios concretos.
 *
 * Por cada mensaje recibido llama a [respond] y envia la respuesta devuelta.
 * Un `null` significa que el test no quiere responder.
 */
class ScriptedServer(
    private val respond: (ProtocolMessage) -> ProtocolMessage?,
) : AutoCloseable {

    private val serverSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val running = AtomicBoolean(false)
    private val sockets = CopyOnWriteArrayList<Socket>()

    val port: Int
        get() = serverSocket.localPort

    val received = CopyOnWriteArrayList<ProtocolMessage>()

    fun start(): ScriptedServer {
        if (!running.compareAndSet(false, true)) {
            return this
        }
        Thread({ acceptLoop() }, "scripted-server-accept").apply {
            isDaemon = true
            start()
        }
        return this
    }

    private fun acceptLoop() {
        while (running.get()) {
            val socket = try {
                serverSocket.accept()
            } catch (exception: IOException) {
                break
            }

            sockets += socket
            Thread({ serve(socket) }, "scripted-server-client").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun serve(socket: Socket) {
        runCatching {
            socket.use {
                val reader = BufferedReader(
                    InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8),
                )
                val writer = BufferedWriter(
                    OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8),
                )

                while (true) {
                    val line = reader.readLine() ?: break
                    val message = ProtocolCodec.decode(line)
                    received += message

                    val response = respond(message) ?: continue
                    synchronized(writer) {
                        writer.write(ProtocolCodec.encode(response))
                        writer.write("\n")
                        writer.flush()
                    }
                }
            }
        }
    }

    override fun close() {
        running.set(false)
        runCatching { serverSocket.close() }
        sockets.forEach { socket -> runCatching { socket.close() } }
        sockets.clear()
    }
}
