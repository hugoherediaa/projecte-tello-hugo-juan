package com.tello.missioncontrol.shared.config

import java.nio.file.Files
import java.nio.file.Path

/**
 * Resuelve rutas de configuracion relativas al proyecto.
 *
 * Las rutas relativas se buscan desde el directorio de trabajo actual hacia
 * arriba. Asi funcionan tanto al ejecutar desde la raiz del repositorio como
 * desde un submodulo (por ejemplo `ServidorTelloProject/` o `client/`).
 * Si el fichero no existe, la ruta se resuelve respecto a la raiz del proyecto
 * cuando se encuentra `settings.gradle.kts`; en caso contrario, respecto al
 * directorio de trabajo actual.
 */
object ConfigPaths {

    fun resolve(
        path: String,
        workingDirectory: Path = Path.of("").toAbsolutePath(),
    ): Path {
        val candidate = Path.of(path)
        if (candidate.isAbsolute) {
            return candidate.normalize()
        }

        val base = workingDirectory.toAbsolutePath().normalize()
        var directory: Path? = base
        while (directory != null) {
            val resolved = directory.resolve(candidate).normalize()
            if (Files.exists(resolved)) {
                return resolved
            }
            directory = directory.parent
        }

        val projectRoot = generateSequence(base) { it.parent }
            .firstOrNull { Files.isRegularFile(it.resolve("settings.gradle.kts")) }
        return (projectRoot ?: base).resolve(candidate).normalize()
    }
}
