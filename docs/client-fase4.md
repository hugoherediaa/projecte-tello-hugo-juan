# Cliente TCP/TLS — Fase 4 (Juan)

Esta guía describe la aplicación cliente implementada en el módulo `:client`.
El cliente se conecta al servidor, inicia sesion, entra en la cola, recibe el
turno, envia ordenes de vuelo con el token y libera el turno.

## 1. Alcance

- Conexion TCP o TLS con el servidor.
- `AUTH_LOGIN` y almacenamiento del token de sesion.
- `QUEUE_JOIN`, `QUEUE_LEAVE` y `QUEUE_STATUS`.
- Recepcion de `QUEUE_UPDATE`, `TURN_GRANTED` y `TURN_ENDED`.
- Envio de `FLIGHT_ORDER` con el token de turno.
- Liberacion voluntaria del turno con `TURN_RELEASE`.
- Heartbeat con `PING` cada 15 segundos.
- Cierre ordenado y liberacion del turno al desconectar.
- CLI interactiva para probar el flujo completo.

La visualizacion detallada de telemetria y los controles graficos quedan para la
Fase 5; en esta fase la telemetria solo se almacena y se muestra de forma
resumida con el comando `telemetry`.

## 2. Estructura

```text
client/src/main/kotlin/com/tello/missioncontrol/client/
├── Main.kt                      CLI interactiva
├── ClientConfig.kt              configuracion de conexion
├── ClientException.kt           errores de red, timeout y servidor
├── ClientState.kt               ClientSnapshot observable
├── TelloClient.kt               fachada del cliente
├── tcp/
│   ├── BoundedLineReader.kt     framing por lineas (64 KiB)
│   ├── ControlChannel.kt        socket, lectura, escritura y heartbeat
│   ├── RequestTracker.kt        correlacion por requestId
│   └── SocketFactory.kt         socket TCP o SSL/TLS
├── authentication/
│   └── AuthService.kt           AUTH_LOGIN / AUTH_OK
├── commands/
│   ├── QueueService.kt          QUEUE_JOIN / LEAVE / STATUS
│   └── FlightService.kt         FLIGHT_ORDER / TURN_RELEASE
├── telemetry/
│   └── TelemetryStore.kt        ultima telemetria recibida
└── controls/
    └── FlightController.kt      comandos y rangos de vuelo
```

`ClientSnapshot` contiene conexion, usuario, `ParticipantState`, posicion en la
cola, `TurnToken`, telemetria, ultimo `FlightResult` y ultimo error. Se publica
como `StateFlow` desde `TelloClient.state`.

## 3. Flujo de mensajes

| Accion | Envia | Espera | Estado |
| --- | --- | --- | --- |
| `login` | `AUTH_LOGIN` + `Credentials` | `AUTH_OK` / `ERROR` | guarda token; `OBSERVING` |
| `join` | `QUEUE_JOIN` | `QUEUE_UPDATE` | `WAITING` + posicion |
| `status` | `QUEUE_STATUS` | `QUEUE_UPDATE` | refresca posicion |
| `leave` | `QUEUE_LEAVE` | `QUEUE_UPDATE` | `OBSERVING` |
| turno | — | `TURN_GRANTED` | `PILOTING` + `TurnToken` |
| orden | `FLIGHT_ORDER` | `FLIGHT_RESULT` / `ERROR` | guarda resultado |
| `release` | `TURN_RELEASE` | `TURN_ENDED` | limpia token; `OBSERVING` |
| heartbeat | `PING` | `PONG` | mantiene la conexion |

Reglas aplicadas del contrato:

- Cada peticion lleva un `requestId` UUID generado por el cliente.
- El `sessionToken` va en el sobre a partir del login.
- El `turnToken` va en el payload de `FLIGHT_ORDER` y `TURN_RELEASE`.
- Los eventos asincronos no consumen peticiones pendientes.
- `TURN_ENDED` sin `requestId` tambien confirma un `TURN_RELEASE` pendiente.
- Un `ERROR` con `requestId` se propaga como `ServerErrorException`.

## 4. Configuracion

`client/src/main/resources/client.properties`:

| Clave | Defecto | Descripcion |
| --- | --- | --- |
| `server.host` | `127.0.0.1` | Host del servidor. |
| `server.port` | `5000` | Puerto TCP plano. |
| `server.tls.enabled` | `false` | Activa TLS. |
| `server.tls.port` | `5001` | Puerto TLS; se usa si TLS esta activo. |
| `server.tls.truststore` | vacio | Truststore opcional. Vacio usa el del sistema. |
| `server.tls.truststore.password` | vacio | Contrasena del truststore. |
| `client.connect.timeout.ms` | `5000` | Timeout de conexion. |
| `client.request.timeout.ms` | `5000` | Timeout de peticiones normales. |
| `client.flight.timeout.ms` | `12000` | Timeout de `FLIGHT_ORDER`. |
| `client.heartbeat.interval.seconds` | `15` | Intervalo de `PING`. |

`ClientConfig.effectivePort` elige automaticamente `server.tls.port` o
`server.port` segun `server.tls.enabled`.

El servidor de Hugo todavia no expone TLS. El soporte del cliente esta listo,
pero permanece desactivado por defecto hasta que el servidor lo implemente.

## 5. Uso de la CLI

```powershell
.\gradlew.bat :client:run
```

Arranque con usuario y contrasena (util para pruebas locales):

```powershell
$env:TELLO_PASSWORD = "secreto"
.\gradlew.bat :client:run --args="--user juan"
```

Comandos disponibles:

```text
connect | login <usuario> | join | leave | status | release
takeoff | land | emergency
up|down|left|right|forward|back <cm>    (20-500 cm)
cw|ccw <grados>                          (1-360)
telemetry | help | quit | exit
```

La contrasena se lee con `System.console().readPassword()` cuando hay consola.
Nunca se escribe en logs. Para automatizacion local se puede usar
`--password` o `TELLO_PASSWORD`; no se recomienda en entornos compartidos.

## 6. Servidor falso para pruebas manuales

Mientras el servidor real no tenga autenticacion ni cola, el modulo de test
incluye un servidor falso que implementa el flujo de la Fase 4.

```powershell
.\gradlew.bat :client:fakeServer --args="5000"
```

En otra terminal:

```powershell
$env:TELLO_PASSWORD = "secreto"
.\gradlew.bat :client:run --args="--user juan"
```

Credenciales del servidor falso: `juan` / `secreto`. El servidor concede el
turno poco despues de `join`, acepta `FLIGHT_ORDER`, confirma `TURN_RELEASE` y
responde `PONG`.

El servidor falso vive en `src/test` y no forma parte del artefacto de
produccion.

## 7. Tests

| Test | Cobertura |
| --- | --- |
| `ClientConfigTest` | propiedades, TLS y timeouts. |
| `RequestTrackerTest` | correlacion, timeout, errores, `TURN_ENDED` sin `requestId`. |
| `ControlChannelTest` | PING/PONG, cierre remoto y conexion rechazada. |
| `AuthServiceTest` | login correcto y credenciales invalidas. |
| `QueueServiceTest` | `QUEUE_JOIN` y `QUEUE_LEAVE`. |
| `FlightServiceTest` | `FLIGHT_ORDER` con token y `TURN_RELEASE`. |
| `FlightControllerTest` | comandos, rangos y construccion de `FlightOrder`. |
| `TelloClientIntegrationTest` | flujo completo contra `FakeControlServer`. |

```powershell
.\gradlew.bat :client:test
```

## 8. Dependencia con el servidor real

El contrato esta implementado en `:shared`, pero el `MessageDispatcher` del
servidor todavia responde `NOT_IMPLEMENTED` para todo salvo `PING`. La prueba
de extremo a extremo contra el servidor real queda pendiente de las fases de
autenticacion y cola de Hugo.

Puntos a confirmar cuando esas fases esten listas:

- Si una orden invalida responde `ERROR {INVALID_COMMAND}` o
  `FLIGHT_RESULT {accepted=false}`. El cliente admite ambos.
- Si el `TURN_ENDED` de la liberacion lleva el `requestId` de `TURN_RELEASE`.
  El cliente admite ambos.
- Si el servidor envia actualizaciones espontaneas de cola con
  `requestId: null`. El cliente las trata como eventos.

## 9. Decisiones de diseno

- Un unico bucle de lectura y escrituras serializadas con `Mutex`.
- Peticiones correlacionadas por `requestId` y timeout configurable.
- Heartbeat propio del cliente; el servidor no envia `PING`.
- Sin reconexion automatica en esta fase.
- Al cerrar, si el usuario pilota se intenta `TURN_RELEASE` con un timeout
  corto antes de cerrar el socket.
