package com.tello.missioncontrol.shared.config

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class ConfigPathsTest {

    @Test
    fun `una ruta absoluta se devuelve normalizada`() {
        val absolute = Path.of("").toAbsolutePath().resolve("config").resolve("..").resolve("config")
        val resolved = ConfigPaths.resolve(absolute.toString())

        assertEquals(absolute.normalize(), resolved)
    }

    @Test
    fun `encuentra un fichero relativo desde un submodulo`() {
        val root = Files.createTempDirectory("tello-config-paths")
        try {
            val configDir = Files.createDirectories(root.resolve("config"))
            val certificate = Files.writeString(configDir.resolve("client-truststore.p12"), "pkcs12")
            val moduleDir = Files.createDirectories(root.resolve("ServidorTelloProject"))

            val resolved = ConfigPaths.resolve("config/client-truststore.p12", moduleDir)

            assertEquals(certificate.normalize(), resolved)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `si no existe resuelve respecto a la raiz del proyecto`() {
        val root = Files.createTempDirectory("tello-config-paths")
        try {
            Files.writeString(root.resolve("settings.gradle.kts"), "")
            val moduleDir = Files.createDirectories(root.resolve("client"))

            val resolved = ConfigPaths.resolve("config/no-existe.p12", moduleDir)

            assertEquals(root.resolve("config/no-existe.p12").normalize(), resolved.normalize())
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}
