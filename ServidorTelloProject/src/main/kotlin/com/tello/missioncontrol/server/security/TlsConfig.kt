package com.tello.missioncontrol.server.security

import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/** Error de configuracion de TLS. */
class TlsConfigException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * Contexto TLS del servidor.
 *
 * Carga un keystore PKCS12 con la clave privada y el certificado del servidor y
 * construye un [SSLContext] listo para crear el `SSLServerSocket`.
 *
 * La contrasena del keystore se configura en `server.properties`
 * (`server.tls.keystore.password`) o se sobrescribe con la variable de entorno
 * `SERVER_TLS_KEYSTORE_PASSWORD`. El valor por defecto (`changeit`) es solo
 * para el entorno local de desarrollo.
 */
class TlsConfig private constructor(
    val sslContext: SSLContext,
) {

    companion object {
        const val PROTOCOL = "TLS"

        /**
         * Carga [keystorePath] y construye el contexto TLS.
         *
         * Falla con [TlsConfigException] si el fichero no existe, la contrasena
         * es incorrecta o el keystore no contiene una clave utilizable.
         */
        fun load(
            keystorePath: Path,
            keystoreType: String,
            keystorePassword: CharArray,
        ): TlsConfig {
            if (!Files.isRegularFile(keystorePath)) {
                throw TlsConfigException(
                    "No se encontro el keystore TLS en $keystorePath.",
                )
            }

            val keyStore = try {
                KeyStore.getInstance(keystoreType).apply {
                    Files.newInputStream(keystorePath).use { stream ->
                        load(stream, keystorePassword)
                    }
                }
            } catch (exception: Exception) {
                throw TlsConfigException(
                    "No se pudo cargar el keystore TLS $keystorePath.",
                    exception,
                )
            }

            val keyManagerFactory = try {
                KeyManagerFactory.getInstance(
                    KeyManagerFactory.getDefaultAlgorithm(),
                ).apply {
                    init(keyStore, keystorePassword)
                }
            } catch (exception: Exception) {
                throw TlsConfigException(
                    "No se pudo inicializar el gestor de claves TLS. " +
                        "Comprueba la contrasena del keystore.",
                    exception,
                )
            }

            val context = try {
                SSLContext.getInstance(PROTOCOL).apply {
                    init(keyManagerFactory.keyManagers, null, null)
                }
            } catch (exception: Exception) {
                throw TlsConfigException(
                    "No se pudo crear el contexto TLS.",
                    exception,
                )
            }

            return TlsConfig(context)
        }
    }
}
