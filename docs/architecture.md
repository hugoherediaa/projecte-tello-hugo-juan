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

Estado actual: `tcp`, `security` y `authentication` están implementados (Fases 2
y 3). `udp` lo está por la parte de Juan. El resto se implementará en fases
posteriores.

| Paquete | Fase | Responsabilidad | Contenido |
| --- | --- | --- | --- |
| `tcp` | 2–3 | Aceptar conexiones, leer líneas, autenticar, despachar mensajes y mantener el ciclo de vida de cada cliente. | `TcpServer`, `ClientSession`, `SessionRegistry`, `MessageDispatcher`, `BoundedLineReader`. |
| `security` | 3 | TLS, hash de contraseñas y generación/validación de tokens UUID. | `TlsConfig`, `PasswordHasher`, `TokenService`. |
| `authentication` | 3 | Carga de usuarios, validación de credenciales, control de intentos y sesiones autenticadas. | `UserRecord`, `UsersFileCodec`, `UserFactory`, `UserRepository`, `AuthService`, `LoginAttemptTracker`, `CreateUserTool`. |
| `queue` | 4 | Cola FIFO, exclusión mutua, concesión de turnos y temporizador de 60 s. | `TurnQueue`, `TurnManager`, `TurnTimer`. |
| `udp` | 2 | Socket UDP hacia el Tello: comandos al puerto 8889 y recepción en 8890. | `TelloCommandClient`, `TelloTelemetryReceiver`. |
| `telemetry` | 5 | Normalizar la telemetría y difundirla a los clientes conectados. | `TelemetryService`, `TelemetryBroadcaster`. |
| `api` | 5 | Servidor HTTP con `com.sun.net.httpserver.HttpServer` y endpoints de solo lectura. | `ApiServer`, handlers de cola, historial y telemetría. |
| `simulator` | 3 | Detectar el dron real y arrancar/cerrar el simulador con `ProcessBuilder`. | `DroneModeDetector`, `SimulatorProcess`. |
| `watchdog` | — | Supervisar heartbeats, detectar desconexiones y liberar turnos huérfanos. | `ConnectionWatchdog`. |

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

El cliente de Juan debe conectarse al puerto 5001 con TLS y validar el
certificado del servidor. El puerto 5000 solo sirve para diagnóstico local y
rechaza `AUTH_LOGIN` con `INVALID_COMMAND`.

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
| `server.api.enabled` | `true` | Habilita la API REST. |
| `server.api.host` | `127.0.0.1` | Interfaz de la API REST (solo local por defecto). |
| `server.api.port` | `8080` | Puerto de la API REST. |
| `server.api.history.max.entries` | `200` | Turnos completados retenidos en memoria. |
| `server.api.history.default.limit` | `50` | Límite por defecto de `/history`. |
| `server.api.history.max.limit` | `200` | Límite máximo aceptado por `/history`. |
| `server.api.telemetry.max.age.ms` | `5000` | Antigüedad máxima para considerar la telemetría disponible. |
| `server.drone.enabled` | `false` | Arranca el dron real o el simulador al iniciar el servidor. |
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
| `auth.max.login.attempts` | `3` | Intentos fallidos de login por conexión antes de cerrarla. |
| `server.tcp.plain.enabled` | `false` | Habilita el canal TCP plano en `server.tcp.port`. |
| `server.tls.enabled` | `true` | Habilita el canal TLS en `server.tls.port`. |
| `server.tls.keystore.path` | `config/tello-keystore.p12` | Ruta del keystore PKCS12 del servidor. |
| `server.tls.keystore.type` | `PKCS12` | Tipo de keystore. |

La contraseña del keystore no se escribe en `server.properties`: se pasa por la
variable de entorno `SERVER_TLS_KEYSTORE_PASSWORD`. Si TLS está activo y falta
el keystore o la contraseña, el servidor no arranca. Si los dos canales están
desactivados, tampoco arranca.

### 7.1. Keystore TLS

- Formato PKCS12.
- Ruta por defecto: `config/tello-keystore.p12`.
- Contraseña por `SERVER_TLS_KEYSTORE_PASSWORD`.
- El keystore real no se versiona.

Generación para desarrollo:

```powershell
keytool -genkeypair -alias tello -keyalg RSA -keysize 2048 -validity 3650 `
  -dname "CN=localhost" -ext "SAN=dns:localhost,ip:127.0.0.1" `
  -storetype PKCS12 -keystore config/tello-keystore.p12 `
  -storepass changeit -keypass changeit -noprompt
```

Los tests usan `src/test/resources/tls/test-keystore.p12` y
`test-truststore.p12`, autofirmados para `localhost` y `127.0.0.1`.

### 7.2. Usuarios y alta

Los usuarios se cargan al arrancar desde
`server/src/main/resources/users.json`:

```json
{
  "version": 1,
  "algorithm": "SHA-256",
  "users": [
    { "username": "demo", "salt": "...", "passwordHash": "..." }
  ]
}
```

- `salt` y `passwordHash` están en Base64.
- El usuario demo es `demo` / `demo` y debe sustituirse en producción.
- El repositorio valida versión, algoritmo, duplicados, campos vacíos y tamaños
  de salt (16 bytes) y hash (32 bytes); si algo falla, el servidor no arranca.

Alta de usuarios:

```powershell
# Imprime la entrada JSON
.\gradlew.bat :server:createUser

# Actualiza un fichero concreto
.\gradlew.bat :server:createUser -PusersFile=ruta/users.json
```

La contraseña se pide por consola o se pasa por `TELLO_USER_PASSWORD` para
automatización. Nunca se guarda ni se imprime en claro.

## 8. Estados de un participante

| Estado | Significado |
| --- | --- |
| `OBSERVING` | Conectado, sin turno y sin estar en la cola. |
| `WAITING` | Dentro de la cola, esperando turno. |
| `PILOTING` | Tiene el control y un token de turno válido. |
| `DISCONNECTED` | La conexión se ha perdido o se ha cerrado. |

## 9. Seguridad

- El canal real es TLS con `SSLServerSocket` en el puerto 5001.
- El puerto 5000 es opcional, está desactivado por defecto y rechaza el login
  con `INVALID_COMMAND`.
- Las contraseñas se guardan como `SHA-256(salt ‖ password)` con salt de 16
  bytes y comparación en tiempo constante (`MessageDigest.isEqual`).
- El login emite un `SessionToken` UUID ligado a la conexión. Solo hay una
  sesión por usuario: un login nuevo revoca el token anterior y cierra la
  conexión anterior.
- Todos los mensajes salvo `AUTH_LOGIN` y `PING` validan el token de sesión.
- Tras 3 fallos de login por conexión, el servidor responde
  `INVALID_CREDENTIALS` y cierra la conexión.
- El token de turno (Fase 4) será independiente y caducará a los 60 segundos.
- Las contraseñas y los tokens no se escriben en logs ni en documentación.
- El keystore, las contraseñas y los certificados privados no se suben al
  repositorio.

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

### Fase 3
- `PasswordHasher` con SHA-256 y salt individual.
- Alta de usuarios con `:server:createUser` y `users.json`.
- `UserRepository`, `AuthService` y `LoginAttemptTracker`.
- `TokenService` con UUID, TTL, binding a conexión y una sesión por usuario.
- Integración de `AUTH_LOGIN`/`AUTH_OK` y validación del token en el TCP.
- TLS con `SSLServerSocket`, keystore PKCS12 y tests de integración TLS.
- Canal plano opcional que rechaza el login.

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
