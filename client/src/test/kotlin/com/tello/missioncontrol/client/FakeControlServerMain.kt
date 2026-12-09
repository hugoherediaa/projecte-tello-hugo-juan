package com.tello.missioncontrol.client

/**
 * Arranca el servidor falso para probar la CLI manualmente:
 *
 * ```text
 * .\gradlew.bat :client:fakeServer --args="5000"
 * .\gradlew.bat :client:run
 * ```
 *
 * Usuario de prueba: `juan` / `secreto`.
 */
fun main(args: Array<String>) {
    val port = args.firstOrNull()?.toIntOrNull() ?: 5000
    val server = FakeControlServer(bindPort = port).start()

    Runtime.getRuntime().addShutdownHook(
        Thread({ server.close() }, "fake-control-shutdown"),
    )

    println("FakeControlServer escuchando en 127.0.0.1:${server.port}")
    println("Usuario: juan | Contrasena: secreto")

    Thread.currentThread().join()
}
