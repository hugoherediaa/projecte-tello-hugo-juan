package com.tello.missioncontrol.server.security

import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class TlsConfigTest {

    private val keystore: Path = resourcePath("/tls/test-keystore.p12")

    @Test
    fun `carga el keystore de test y crea el contexto`() {
        val config = TlsConfig.load(keystore, "PKCS12", PASSWORD)

        assertNotNull(config.sslContext.serverSocketFactory)
    }

    @Test
    fun `falla si el keystore no existe`() {
        assertFailsWith<TlsConfigException> {
            TlsConfig.load(Path.of("no-existe-keystore.p12"), "PKCS12", PASSWORD)
        }
    }

    @Test
    fun `falla con contrasena incorrecta`() {
        assertFailsWith<TlsConfigException> {
            TlsConfig.load(keystore, "PKCS12", "contrasena-mala".toCharArray())
        }
    }

    @Test
    fun `falla con un tipo de keystore desconocido`() {
        assertFailsWith<TlsConfigException> {
            TlsConfig.load(keystore, "TIPO-QUE-NO-EXISTE", PASSWORD)
        }
    }

    private fun resourcePath(name: String): Path =
        Path.of(requireNotNull(javaClass.getResource(name)).toURI())

    companion object {
        private val PASSWORD = "changeit".toCharArray()
    }
}
