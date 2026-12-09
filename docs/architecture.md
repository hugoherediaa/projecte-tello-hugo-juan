# Arquitectura — Tello Mission Control Hub

Documento de arquitectura del proyecto. Describe la organización del proyecto,
las responsabilidades de cada paquete y cómo se comunican cliente y servidor.

## 1. Visión general

El sistema permite que varios usuarios se conecten a un servidor central,
esperen en una cola FIFO y piloten un dron Tello por turnos de 60 segundos.
Mientras un usuario pilota, el resto puede observar la telemetría.

Componentes:

- **Servidor central (Hugo):** autenticación, seguridad, cola de turnos,
  comunicación con el dron, telemetría y API REST.
- **Cliente (Juan):** conexión TCP/TLS, login, solicitud de turno, envío de
  órdenes y visualización de telemetría.
- **Dron Tello o simulador:** recibe comandos por UDP y publica telemetría.
- **Módulo `shared`:** modelos y contrato de comunicación usados por ambos.

## 2. Módulos Gradle

| Módulo | Carpeta | Responsabilidad |
| --- | --- | --- |
| `:server` | `ServidorTelloProject/` | Servidor central y seguridad. |
| `:shared` | `shared/` | Modelos de datos y contrato del protocolo. |
| `:client` | `client/` | Aplicación cliente de Juan. |

La carpeta física del servidor conserva el nombre `ServidorTelloProject` por
decisión de la Fase 1, pero el módulo Gradle se llama `:server`. El cliente
vive en `client/` y comparte modelos y protocolo con `:shared`.

## 3. Paquetes del servidor

Estado actual: `tcp` está implementado en la Fase 2 de Hugo y `udp`/`simulator`
en la Fase 2/3 de Juan. El resto se implementará en fases posteriores.

| Paquete | Fase | Responsabilidad | Contenido previsto |
| --- | --- | --- | --- |
| `tcp` | 2 | Aceptar conexiones, leer líneas, despachar mensajes y mantener el ciclo de vida de cada cliente. | `TcpServer`, `ClientSession`, `SessionRegistry`, `MessageDispatcher`, `BoundedLineReader` y `ProtocolCodec`. |
| `security` | 3 | Cifrado TLS, hash de contraseñas y generación/validación de tokens UUID. | `TlsConfig`, `PasswordHasher`, `TokenService`. |
| `authentication` | 3 | Carga de usuarios, validación de credenciales y sesiones autenticadas. | `UserRepository`, `AuthService`, `SessionRegistry`. |
| `queue` | 4 | Cola FIFO, exclusión mutua, concesión de turnos y temporizador de 60 s. | `TurnQueue`, `TurnManager`, `TurnTimer`. |
| `udp` | 2 | Socket UDP hacia el Tello: comandos al puerto 8889 y recepción en 8890. | `TelloCommandClient`, `TelloTelemetryReceiver`, `DroneController` y `UdpDroneController`. |
| `telemetry` | 2 | Normalizar la telemetría y difundirla a los clientes conectados. | `TelemetryService`, `TelemetryBroadcaster`. |
| `api` | 5 | Servidor HTTP con `com.sun.net.httpserver.HttpServer` y endpoints de solo lectura. | `ApiServer`, handlers de cola, historial y telemetría. |
| `simulator` | 3 | Detectar el dron real, arrancar/cerrar el simulador con `ProcessBuilder` y capturar su salida. | `DroneMode`, `DroneModeDetector`, `TelloSimulator`, `SimulatorMain`, `SimulatorProcess` y `DroneRuntime`. |
| `watchdog` | 2 | Supervisar heartbeats, detectar desconexiones y liberar turnos huérfanos. | `ConnectionWatchdog`. |

## 4. Paquetes compartidos

| Paquete | Responsabilidad |
| --- | --- |
| `com.tello.missioncontrol.shared.models` | Credenciales, tokens, cola, estados, órdenes de vuelo, telemetría y errores. |
| `com.tello.missioncontrol.shared.protocol` | Sobre común, tipos de mensaje, payloads, codec JSON y constantes del protocolo. |

Los modelos son inmutables, serializables con kotlinx.serialization y usan
timestamps en epoch milliseconds. Las unidades van en el nombre del campo
(`heightCm`, `temperatureC`, `speedCmS`).

## 5. Paquetes del cliente

| Paquete | Responsabilidad |
| --- | --- |
| `tcp` | Conexión TCP/TLS, framing, correlación por `requestId` y heartbeat. |
| `authentication` | Login y almacenamiento del token de sesión. |
| `commands` | Solicitudes de cola y órdenes de vuelo. |
| `telemetry` | Recepción y almacenamiento de telemetría. |
| `controls` | Validación de comandos y bloqueo cuando el usuario no pilota. |

Clases principales: `TelloClient`, `ClientConfig`, `ClientSnapshot`,
`ControlChannel`, `RequestTracker`, `AuthService`, `QueueService`,
`FlightService`, `FlightController` y `TelemetryStore`.

## 6. Comunicación

| Canal | Puerto | Uso |
| --- | --- | --- |
| TCP | 5000 | Protocolo de control (Fase 2; el cliente lo usa en la Fase 4). |
| TCP/TLS | 5001 | Protocolo de control cifrado (cliente preparado; servidor pendiente). |
| HTTP | 8080 | API REST de solo lectura (Fase 5). |
| UDP | 8889 | Comandos al Tello. |
| UDP | 8890 | Telemetría del Tello. |

El protocolo de control usa **JSON por líneas**: un mensaje compacto por línea,
UTF-8, terminado en `\n`. El detalle está en [protocol.md](protocol.md).

Flujo resumido:

1. El cliente abre TCP/TLS y envía `AUTH_LOGIN`.
2. El servidor valida las credenciales y devuelve `AUTH_OK` con un token de sesión.
3. El cliente envía `QUEUE_JOIN` y recibe actualizaciones de su posición.
4. Cuando le toca, el servidor envía `TURN_GRANTED` con un token de turno.
5. El piloto envía `FLIGHT_ORDER`; el servidor valida el token y habla con el dron por UDP.
6. La telemetría se reenvía a todos los clientes conectados con `TELEMETRY`.
7. El turno termina por `TURN_RELEASE`, por caducidad de 60 s o por desconexión.
8. La API REST consulta el estado del gestor de turnos y de telemetría.

## 7. Configuración

El servidor lee `ServidorTelloProject/src/main/resources/server.properties`.
Las variables de entorno tienen prioridad sobre el fichero y este sobre los
valores por defecto. El nombre de la variable se obtiene en mayúsculas y
cambiando puntos por guiones bajos: `server.tcp.port` → `SERVER_TCP_PORT`.

| Clave | Defecto | Descripción |
| --- | --- | --- |
| `server.tcp.host` | `0.0.0.0` | Interfaz de escucha del servidor TCP. |
| `server.tcp.port` | `5000` | Puerto TCP sin cifrar. |
| `server.tcp.idle.timeout.seconds` | `45` | Cierre por inactividad. |
| `server.tls.port` | `5001` | Puerto TCP con TLS. |
| `server.api.host` | `0.0.0.0` | Interfaz de la API REST. |
| `server.api.port` | `8080` | Puerto de la API REST. |
| `tello.host` | `192.168.10.1` | Dirección del Tello. |
| `tello.command.port` | `8889` | Puerto UDP de comandos. |
| `tello.telemetry.port` | `8890` | Puerto UDP de telemetría. |
| `tello.mode` | `auto` | `auto`, `real` o `simulator`. |
| `tello.detection.timeout.ms` | `1500` | Espera máxima al comprobar el dron real. |
| `simulator.host` | `127.0.0.1` | Interfaz del simulador. |
| `simulator.ready.timeout.ms` | `10000` | Espera máxima a que el simulador arranque. |
| `simulator.state.interval.ms` | `500` | Intervalo de telemetría simulada. |
| `simulator.initial.battery` | `87` | Batería inicial simulada (0-100). |
| `turn.duration.seconds` | `60` | Duración máxima de un turno. |
| `session.token.ttl.seconds` | `28800` | Vida del token de sesión (8 horas). |

## 8. Estados de un participante

| Estado | Significado |
| --- | --- |
| `OBSERVING` | Conectado, sin turno y sin estar en la cola. |
| `WAITING` | Dentro de la cola, esperando turno. |
| `PILOTING` | Tiene el control y un token de turno válido. |
| `DISCONNECTED` | La conexión se ha perdido o se ha cerrado. |

## 9. Seguridad

- El tráfico TCP se cifrará con `SSLServerSocket` en la Fase 3.
- En la Fase 2 el puerto 5000 no está cifrado; solo debe usarse en local o en una red de confianza.
- Las contraseñas se almacenarán con SHA-256 y salt individual.
- El login emite un token de sesión UUID; el turno emite además un token de
  turno UUID con caducidad de 60 segundos.
- Cada orden de vuelo se valida contra el token de sesión y el token de turno.
- Las contraseñas y los tokens no se escriben en logs ni en documentación.
- Los secretos y certificados no se suben al repositorio.

## 10. Estado de implementación

### Fase 1
- Estructura Gradle multi-módulo `:server`, `:shared` y `:client`.
- Modelos compartidos y contrato TCP documentado.
- Cliente mínimo de Juan integrado y compilando.

### Fase 2
- Servidor TCP en `server/tcp` con una corrutina por conexión.
- Codec JSON en `shared/protocol`.
- `PING`/`PONG`, errores controlados y `NOT_IMPLEMENTED` para fases futuras.
- Cierre por inactividad de 45 segundos.
- Tests del codec y de integración con sockets reales.

### Fase 3 (Juan)
- Cliente UDP del Tello en `server/udp` con comandos y telemetría.
- Detección automática del dron real en `192.168.10.1`.
- Simulador UDP en `server/simulator`, lanzado con `ProcessBuilder`.
- Captura de la salida del simulador y cierre controlado del proceso.
- `DroneRuntime` decide entre modo real y simulado (`tello.mode`).

### Fase 4 (Juan)
- Cliente TCP/TLS en `client/tcp` con framing, correlación y heartbeat.
- Login con `AUTH_LOGIN`, token de sesión y cierre ordenado.
- Solicitudes de cola y recepción de `QUEUE_UPDATE`/`TURN_GRANTED`.
- Envío de `FLIGHT_ORDER` con token de turno y `TURN_RELEASE`.
- CLI interactiva y servidor falso de test (`FakeControlServer`).

### Pendiente
- TLS y autenticación (Fase 3 de Hugo).
- Cola, turnos y exclusión mutua (Fase 4 de Hugo).
- Telemetría hacia los clientes TCP, REST y watchdog.
- Contrato OpenAPI (Fase 5).
- Prueba extremo a extremo del cliente contra el servidor real.

## 11. Referencias

- [Protocolo TCP](protocol.md)
- [Flujo de trabajo Git](git-workflow.md)
- [Guía de inicio del cliente](client-fase1.md)
- [Cliente TCP/TLS — Fase 4](client-fase4.md)
- [README del proyecto](../README.md)
