package com.tello.missioncontrol.client.tcp

import com.tello.missioncontrol.client.ClientConfig
import com.tello.missioncontrol.shared.config.ConfigPaths
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Files
import java.security.KeyStore
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory

/**
 * Abre un `Socket` TCP plano o un `SSLSocket` segun [ClientConfig.tlsEnabled].
 *
 * Si no se configura truststore se usa el almacen de confianza del sistema.
 */
object SocketFactory {

    fun open(config: ClientConfig): Socket {
        val socket = Socket()
        socket.tcpNoDelay = true

        try {
            socket.connect(
                InetSocketAddress(config.serverHost, config.effectivePort),
                config.connectTimeoutMs,
            )
        } catch (exception: Exception) {
            runCatching { socket.close() }
            throw exception
        }

        if (!config.tlsEnabled) {
            return socket
        }

        return try {
            val ssl = context(config).socketFactory
                .createSocket(socket, config.serverHost, config.effectivePort, true) as SSLSocket
            ssl.soTimeout = config.connectTimeoutMs
            ssl.startHandshake()
            ssl.soTimeout = 0
            ssl
        } catch (exception: Exception) {
            runCatching { socket.close() }
            throw exception
        }
    }

    private fun context(config: ClientConfig): SSLContext {
        val truststore = config.tlsTruststore?.takeIf { it.isNotBlank() }
            ?: return SSLContext.getDefault()

        val password = config.tlsTruststorePassword?.toCharArray() ?: CharArray(0)
        val truststorePath = ConfigPaths.resolve(truststore)
        val keyStore = KeyStore.getInstance("PKCS12").apply {
            Files.newInputStream(truststorePath).use { input -> load(input, password) }
        }
        val trustManagerFactory = TrustManagerFactory
            .getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(keyStore) }

        return SSLContext.getInstance("TLS").apply {
            init(null, trustManagerFactory.trustManagers, null)
        }
    }
}
