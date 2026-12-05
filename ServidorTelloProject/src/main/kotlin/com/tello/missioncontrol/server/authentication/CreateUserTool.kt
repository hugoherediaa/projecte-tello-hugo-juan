package com.tello.missioncontrol.server.authentication

import java.nio.file.Files
import java.nio.file.Paths
import kotlin.system.exitProcess

private const val USERS_FILE_PROPERTY = "tello.users.file"
private const val PASSWORD_ENVIRONMENT = "TELLO_USER_PASSWORD"

/**
 * Herramienta de alta de usuarios.
 *
 * Pide usuario y contrasena, calcula el salt y el hash con [UserFactory] y
 * actualiza `users.json` o imprime la entrada JSON. La contrasena nunca se
 * imprime ni se guarda en claro.
 */
fun main(args: Array<String>) {
    try {
        run(args)
    } catch (exception: Exception) {
        System.err.println("Error: ${exception.message}")
        exitProcess(1)
    }
}

private fun run(args: Array<String>) {
    val options = parseOptions(args)
    val username = options.username ?: readUsername()
    val password = readPassword()

    val record = UserFactory.create(username, password)
    val filePath = options.file ?: System.getProperty(USERS_FILE_PROPERTY)

    if (filePath == null) {
        println(UsersFileCodec.encodeRecord(record))
        return
    }

    val path = Paths.get(filePath)
    val file = if (Files.exists(path)) {
        UsersFileCodec.decode(Files.readString(path))
    } else {
        UsersFile()
    }

    val existed = file.find(record.username) != null
    val updated = file.withUser(record)

    path.toAbsolutePath().parent?.let(Files::createDirectories)
    Files.writeString(path, UsersFileCodec.encode(updated) + "\n")

    val action = if (existed) "actualizado" else "anadido"
    println("Usuario '${record.username}' $action en ${path.toAbsolutePath()}")
}

private fun readUsername(): String {
    print("Usuario: ")
    val username = readlnOrNull()?.trim().orEmpty()

    if (username.isEmpty()) {
        fail("El usuario no puede estar vacio.")
    }

    return username
}

private fun readPassword(): String {
    val fromEnvironment = System.getenv(PASSWORD_ENVIRONMENT)
    if (!fromEnvironment.isNullOrEmpty()) {
        return fromEnvironment
    }

    val console = System.console()
    val password = if (console != null) {
        val first = console.readPassword("Contrasena: ")
            ?: fail("No se pudo leer la contrasena.")
        val second = console.readPassword("Repite la contrasena: ")
            ?: fail("No se pudo leer la contrasena.")

        if (!first.contentEquals(second)) {
            fail("Las contrasenas no coinciden.")
        }

        String(first)
    } else {
        print("Contrasena (se vera en pantalla): ")
        readlnOrNull().orEmpty()
    }

    if (password.isEmpty()) {
        fail("La contrasena no puede estar vacia.")
    }

    return password
}

private data class Options(
    val username: String?,
    val file: String?,
)

private fun parseOptions(args: Array<String>): Options {
    var username: String? = null
    var file: String? = null
    var index = 0

    while (index < args.size) {
        when (val arg = args[index]) {
            "--file" -> {
                index++
                if (index >= args.size) {
                    fail("Falta la ruta despues de --file.")
                }
                file = args[index]
            }

            "--help", "-h" -> {
                printUsage()
                exitProcess(0)
            }

            else -> when {
                arg.startsWith("--file=") -> file = arg.substringAfter("=")

                arg.startsWith("--") -> fail("Opcion desconocida: $arg")

                username == null -> {
                    username = arg.trim()
                    if (username.isEmpty()) {
                        fail("El usuario no puede estar vacio.")
                    }
                }

                else -> fail("Argumento inesperado: $arg")
            }
        }
        index++
    }

    return Options(username = username, file = file)
}

private fun printUsage() {
    println(
        """
        Uso: createUser [usuario] [--file ruta/users.json]

        Si no se indica usuario, se pide por consola.
        Si no se indica --file, se usa la ruta configurada por Gradle
        o se imprime la entrada JSON por pantalla.
        La contrasena se puede pasar por la variable TELLO_USER_PASSWORD.
        """.trimIndent(),
    )
}

private fun fail(message: String): Nothing {
    System.err.println("Error: $message")
    exitProcess(2)
}
