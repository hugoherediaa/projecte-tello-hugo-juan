# Guía de inicio del cliente — Fase 1 (Juan)

Esta guía traduce la Fase 1 del README a pasos concretos sobre la estructura
Gradle que ya existe. El objetivo es dejar el módulo `:client` creado, con sus
paquetes y su configuración de conexión, sin implementar todavía la red.

## 0. Dónde trabaja cada uno

| Carpeta | Módulo Gradle | Quién | Contenido |
| --- | --- | --- | --- |
| `ServidorTelloProject/` | `:server` | Hugo | Servidor, seguridad, cola y comunicación con el dron. |
| `shared/` | `:shared` | Ambos | Modelos y protocolo común. Cualquier cambio se acuerda. |
| `client/` | `:client` | Juan | Aplicación cliente. **Juan debe crear esta carpeta.** |
| `gradle/` | — | Nadie programa aquí | Wrapper y catálogo de versiones. |
| `docs/` | — | Ambos | Arquitectura, protocolo y guías. |
| `openapi/` | — | Ambos (Fase 5) | Contrato REST. |

`gradle/` no es un módulo ni contiene código de la aplicación. Solo se toca
`gradle/libs.versions.toml` cuando haya que añadir o actualizar una dependencia.

## 1. Antes de empezar

Requisito: el PR de Hugo (`HH` → `main`) debe estar mergeado para que Juan tenga
en `main` la estructura Gradle, el módulo `shared` y la documentación.

```bash
git switch main
git pull
git switch -c juan
```

Si Hugo todavía no ha subido su rama, Juan debe esperar o acordar con él una base
temporal. No se crea el cliente desde una versión antigua de `main`.

## 2. Crear el módulo `:client`

Añadir `":client"` en `settings.gradle.kts`:

```kotlin
include(":shared", ":server", ":client")
project(":server").projectDir = file("ServidorTelloProject")
```

Crear `client/build.gradle.kts`:

```kotlin
plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

kotlin {
    jvmToolchain(21)
}

application {
    mainClass.set("com.tello.missioncontrol.client.MainKt")
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.logback.classic)

    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}
```

## 3. Crear los paquetes del cliente

Dentro de `client/src/main/kotlin/com/tello/missioncontrol/client/`, crear:

```text
client/
└── src/main/kotlin/com/tello/missioncontrol/client/
    ├── Main.kt
    ├── ClientConfig.kt
    ├── tcp/
    ├── authentication/
    ├── commands/
    ├── telemetry/
    └── controls/
```

En la Fase 1 los cinco paquetes pueden quedar vacíos con un `.gitkeep` dentro.
No hace falta crear clases placeholder.

Responsabilidad de cada paquete:

| Paquete | Responsabilidad |
| --- | --- |
| `tcp` | Conexión TCP/TLS y framing (Fase 4). |
| `authentication` | Login y token de sesión (Fase 4). |
| `commands` | Solicitudes de cola y órdenes de vuelo (Fase 4). |
| `telemetry` | Recepción y presentación de telemetría (Fase 5). |
| `controls` | Controles de vuelo y bloqueo cuando no se pilota (Fase 5). |

## 4. Crear el arranque mínimo

`Main.kt`:

```kotlin
package com.tello.missioncontrol.client

fun main() {
    val config = ClientConfig.load()

    println("Tello Mission Control - cliente")
    println("Servidor: ${config.serverHost}:${config.serverPort} | TLS: ${config.tlsEnabled}")
    println("Fase 1: estructura preparada; sin conexion todavia.")
}
```

`ClientConfig.kt`:

```kotlin
package com.tello.missioncontrol.client

import java.util.Properties

data class ClientConfig(
    val serverHost: String = "127.0.0.1",
    val serverPort: Int = 5000,
    val tlsEnabled: Boolean = false,
) {
    companion object {
        private const val RESOURCE_NAME = "/client.properties"

        fun load(): ClientConfig {
            val properties = Properties().apply {
                ClientConfig::class.java.getResourceAsStream(RESOURCE_NAME)?.use(::load)
            }

            return ClientConfig(
                serverHost = properties.getProperty("server.host", "127.0.0.1"),
                serverPort = properties.getProperty("server.port", "5000").toIntOrNull() ?: 5000,
                tlsEnabled = properties.getProperty("server.tls.enabled", "false").toBoolean(),
            )
        }
    }
}
```

`client/src/main/resources/client.properties`:

```properties
server.host=127.0.0.1
server.port=5000
server.tls.enabled=false
```

## 5. Usar los modelos compartidos

El cliente no debe crear copias de los modelos. Debe importarlos de `:shared`:

```kotlin
import com.tello.missioncontrol.shared.models.Credentials
import com.tello.missioncontrol.shared.models.FlightOrder
import com.tello.missioncontrol.shared.models.Telemetry
import com.tello.missioncontrol.shared.protocol.ProtocolMessage
```

Reglas:

- Si falta un modelo o un campo, se habla con Hugo antes de añadirlo.
- Los cambios en `shared` se hacen en un PR y se actualiza `docs/protocol.md`.
- El cliente no modifica `shared` por su cuenta en la misma rama sin revisión.

## 6. Leer el protocolo

Antes de empezar la Fase 2 del cliente, leer de `docs/protocol.md`:

- Sección 3: el sobre del mensaje.
- Sección 5: el catálogo de mensajes.
- Sección 11: los flujos de login, cola y vuelo.
- Sección 13: lo que queda pendiente de acordar con Hugo.

No hace falta implementar nada del protocolo en la Fase 1. Solo entenderlo y
confirmar que el contrato es correcto.

## 7. Compilar y arrancar

```bash
./gradlew :client:build
./gradlew :client:run
```

En Windows:

```powershell
.\gradlew.bat :client:build
.\gradlew.bat :client:run
```

Salida esperada:

```text
Tello Mission Control - cliente
Servidor: 127.0.0.1:5000 | TLS: false
Fase 1: estructura preparada; sin conexion todavia.
```

## 8. Commit y pull request

```bash
git add settings.gradle.kts client
git commit -m "feat(client): estructura inicial del cliente"
git push origin juan
```

Abrir un PR de `juan` hacia `main`:

- Revisor: Hugo.
- Descripción: módulo creado, paquetes preparados, configuración de conexión y build correcta.
- No incluir secretos ni configuración local.

## 9. Checklist de la Fase 1 de Juan

- [ ] `:client` añadido en `settings.gradle.kts`.
- [ ] `client/build.gradle.kts` depende de `:shared`.
- [ ] Los cinco paquetes del cliente existen.
- [ ] `ClientConfig` y `client.properties` creados.
- [ ] `Main.kt` arranca sin errores.
- [ ] `./gradlew :client:build` compila.
- [ ] No se han duplicado modelos de `shared`.
- [ ] El protocolo se ha revisado con Hugo.
- [ ] PR abierto desde `juan` hacia `main`.

## 10. Qué NO hacer en la Fase 1

- No implementar sockets TCP/TLS.
- No implementar login real.
- No implementar la cola ni el turno.
- No implementar UDP ni telemetría real.
- No crear interfaz gráfica.
- No modificar `shared` sin acuerdo.

Todo eso corresponde a las fases 2, 3, 4 y 5 del README.

## 11. Enlaces

- [README del proyecto](../README.md)
- [Arquitectura](architecture.md)
- [Protocolo TCP](protocol.md)
- [Flujo de trabajo Git](git-workflow.md)
