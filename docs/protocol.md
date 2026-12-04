# Protocolo TCP — Tello Mission Control

Contrato de comunicacion entre el cliente y el servidor central. Es la
referencia comun para Hugo y Juan. Cualquier cambio debe acordarse y
documentarse aqui antes de implementarlo.

## 1. Alcance

- Transporte: TCP. En la Fase 3 se envolvera con TLS (`SSLServerSocket`).
- Codificacion: JSON compacto en UTF-8, sin BOM.
- Delimitacion: un mensaje por linea, terminado en `\n`.
- Tamano maximo: 64 KiB por linea, incluido el terminador.
- No hay campo de version del protocolo; las reglas de compatibilidad estan en
  la seccion 10.

## 2. Framing

Cada mensaje ocupa exactamente una linea:

```text
{...json compacto...}\n
```

Reglas:

1. El servidor escribe siempre `\n` como terminador.
2. El servidor acepta `\n` y `\r\n` al leer.
3. Las lineas vacias se ignoran.
4. El JSON debe ser un objeto, nunca un array ni un valor suelto.
5. Los saltos de linea dentro de cadenas deben ir escapados (`\n`), nunca en crudo.
6. Si una linea supera los 64 KiB, el servidor responde `MESSAGE_TOO_LARGE` y
   cierra la conexion.
7. Si el JSON no se puede interpretar, el servidor responde
   `MALFORMED_MESSAGE` con `requestId: null` y mantiene la conexion abierta.
8. TLS encapsula el mismo flujo de bytes; el framing no cambia.

## 3. Sobre comun

Todos los mensajes usan el mismo sobre:

```json
{
  "type": "AUTH_LOGIN",
  "requestId": "9f1c2f5e-7a4b-4f2e-9c1d-2b8a6e0f4d31",
  "sessionToken": null,
  "payload": {}
}
```

| Campo | Tipo | Obligatorio | Descripcion |
| --- | --- | --- | --- |
| `type` | string | Si | Tipo de mensaje. Debe coincidir con un valor de `MessageType`. |
| `requestId` | string (UUID) | No | Identificador de la peticion. Obligatorio en mensajes cliente → servidor. |
| `sessionToken` | string | No | Token de sesion. Obligatorio tras el login salvo en `AUTH_LOGIN` y `PING`. |
| `payload` | object | Si | Contenido del mensaje. Si no hay datos, se envia `{}`. |

Los eventos asincronos del servidor (`TURN_GRANTED`, `QUEUE_UPDATE` espontaneo,
`TELEMETRY`, `TURN_ENDED` a terceros) llevan `requestId: null`. Las respuestas
directas repiten el `requestId` de la peticion.

`sessionToken` y `turnToken` nunca se escriben en logs.

## 4. Sesion y tokens

1. `AUTH_LOGIN` se envia sin `sessionToken`.
2. Un login correcto devuelve `AUTH_OK` con un `SessionToken` UUID.
3. A partir de ese momento, el cliente incluye el valor del token de sesion en
   el campo `sessionToken` del sobre.
4. Cuando el usuario obtiene el turno, `TURN_GRANTED` entrega un `TurnToken`
   UUID independiente, valido durante 60 segundos.
5. `FLIGHT_ORDER` y `TURN_RELEASE` incluyen el token de turno en su payload y el
   token de sesion en el sobre.
6. El token de sesion caduca a las 8 horas por defecto
   (`session.token.ttl.seconds`) o al cerrarse la conexion.
7. El token de turno caduca a los 60 segundos o al liberar/cerrar el turno.
8. El servidor permite como maximo tres intentos de login fallidos por conexion;
   despues cierra la conexion.

## 5. Catalogo de mensajes

### Cliente → servidor

| Tipo | Payload | Descripcion |
| --- | --- | --- |
| `AUTH_LOGIN` | `Credentials` | Inicia sesion con usuario y contraseña. |
| `QUEUE_JOIN` | `{}` | Solicita entrar en la cola FIFO. |
| `QUEUE_LEAVE` | `{}` | Abandona la cola sin tener turno. |
| `QUEUE_STATUS` | `{}` | Consulta el estado propio en la cola. |
| `TURN_RELEASE` | `TurnReleasePayload` | Libera voluntariamente el turno. |
| `FLIGHT_ORDER` | `FlightOrder` | Envia una orden de vuelo al dron. |
| `PING` | `{}` | Mantiene viva la conexion. |

### Servidor → cliente

| Tipo | Payload | Descripcion |
| --- | --- | --- |
| `AUTH_OK` | `AuthResult` | Login correcto y token de sesion. |
| `QUEUE_UPDATE` | `QueueUpdatePayload` | Estado y posicion en la cola. |
| `TURN_GRANTED` | `TurnGrantedPayload` | Concesion del turno y token temporal. |
| `TURN_ENDED` | `TurnEndedPayload` | Fin del turno por liberacion, caducidad o desconexion. |
| `FLIGHT_RESULT` | `FlightResult` | Resultado de una orden de vuelo. |
| `TELEMETRY` | `TelemetryPayload` | Telemetria difundida a los clientes. |
| `PONG` | `{}` | Respuesta a `PING`. |
| `ERROR` | `ErrorPayload` | Error de protocolo, autenticacion o ejecucion. |

`QUEUE_STATUS` se responde con `QUEUE_UPDATE` y el mismo `requestId`.
`QUEUE_JOIN` y `QUEUE_LEAVE` tambien se confirman con `QUEUE_UPDATE`.

### Comportamiento de la Fase 2

En la Fase 2 solo esta implementado `PING`. El resto de mensajes del catalogo
responden con errores controlados hasta que lleguen sus fases:

| Mensaje recibido | Respuesta |
| --- | --- |
| `PING` | `PONG` con el mismo `requestId`. |
| `AUTH_LOGIN`, `QUEUE_JOIN`, `QUEUE_LEAVE`, `QUEUE_STATUS`, `TURN_RELEASE`, `FLIGHT_ORDER` | `ERROR` con `NOT_IMPLEMENTED`. |
| Tipos servidor → cliente enviados por el cliente | `ERROR` con `UNSUPPORTED_TYPE`. |
| Tipo que no existe | `ERROR` con `UNSUPPORTED_TYPE`. |
| JSON invalido | `ERROR` con `MALFORMED_MESSAGE` y `requestId: null`. |
| Mensaje sin `requestId` | `ERROR` con `MALFORMED_MESSAGE`. |
| Linea de mas de 64 KiB | `ERROR` con `MESSAGE_TOO_LARGE` y cierre. |
| 45 s sin actividad | Cierre de la conexion. |

`NOT_IMPLEMENTED` es temporal: desaparecera cuando la autenticacion, la cola y
el vuelo esten implementados.

## 6. Payloads

### AUTH_LOGIN — `Credentials`

| Campo | Tipo | Obligatorio | Descripcion |
| --- | --- | --- | --- |
| `username` | string | Si | Nombre de usuario. |
| `password` | string | Si | Contraseña en claro solo dentro del canal TLS (Fase 3). |

### AUTH_OK — `AuthResult`

| Campo | Tipo | Obligatorio | Descripcion |
| --- | --- | --- | --- |
| `username` | string | Si | Usuario autenticado. |
| `sessionToken` | `SessionToken` | Si | Token de sesion emitido. |

`SessionToken`: `value`, `username`, `issuedAtEpochMs`, `expiresAtEpochMs`.

### QUEUE_UPDATE — `QueueUpdatePayload`

| Campo | Tipo | Obligatorio | Descripcion |
| --- | --- | --- | --- |
| `session` | `SessionState` | Si | Estado actual del usuario. |

`SessionState`: `username`, `state`, `queuePosition?`, `estimatedWaitSeconds?`,
`sessionSecondsRemaining?`.

`state` es uno de `OBSERVING`, `WAITING`, `PILOTING`, `DISCONNECTED`.

### TURN_GRANTED — `TurnGrantedPayload`

| Campo | Tipo | Obligatorio | Descripcion |
| --- | --- | --- | --- |
| `turnToken` | `TurnToken` | Si | Token temporal de pilotaje. |

`TurnToken`: `value`, `username`, `issuedAtEpochMs`, `expiresAtEpochMs`,
`sessionSeconds` (60 por defecto).

### TURN_RELEASE — `TurnReleasePayload`

| Campo | Tipo | Obligatorio | Descripcion |
| --- | --- | --- | --- |
| `turnToken` | string | Si | Token del turno que se libera. |

### TURN_ENDED — `TurnEndedPayload`

| Campo | Tipo | Obligatorio | Descripcion |
| --- | --- | --- | --- |
| `reason` | string | Si | `RELEASED`, `EXPIRED`, `DISCONNECTED` o `REPLACED`. |
| `nextPilotUsername` | string | No | Siguiente piloto, si ya se conoce. |

### FLIGHT_ORDER — `FlightOrder`

| Campo | Tipo | Obligatorio | Descripcion |
| --- | --- | --- | --- |
| `turnToken` | string | Si | Token del turno activo. |
| `command` | string | Si | Valor de `FlightCommand`. |
| `value` | integer | No | Parametro numerico segun el comando. |

### FLIGHT_RESULT — `FlightResult`

| Campo | Tipo | Obligatorio | Descripcion |
| --- | --- | --- | --- |
| `accepted` | boolean | Si | `true` si el dron acepto la orden. |
| `command` | string | Si | Comando ejecutado o rechazado. |
| `droneResponse` | string | No | Respuesta textual del Tello o del simulador. |
| `error` | `ServerError` | No | Detalle si `accepted` es `false`. |
| `executedAtEpochMs` | long | Si | Momento de la ejecucion o rechazo. |

### TELEMETRY — `TelemetryPayload`

| Campo | Tipo | Obligatorio | Descripcion |
| --- | --- | --- | --- |
| `telemetry` | `Telemetry` | Si | Datos normalizados del dron. |

`Telemetry`: `batteryPercent`, `heightCm`, `temperatureC`, `speedCmS`,
`capturedAtEpochMs`.

### ERROR — `ErrorPayload`

| Campo | Tipo | Obligatorio | Descripcion |
| --- | --- | --- | --- |
| `error` | `ServerError` | Si | Codigo, mensaje y detalle opcional. |

`ServerError`: `code`, `message`, `details?`.

## 7. Ordenes de vuelo

| Comando | `value` | Efecto |
| --- | --- | --- |
| `TAKEOFF` | No | Despega. |
| `LAND` | No | Aterriza. |
| `UP` | Si, cm (20–500) | Sube. |
| `DOWN` | Si, cm (20–500) | Baja. |
| `LEFT` | Si, cm (20–500) | Desplaza a la izquierda. |
| `RIGHT` | Si, cm (20–500) | Desplaza a la derecha. |
| `FORWARD` | Si, cm (20–500) | Avanza. |
| `BACK` | Si, cm (20–500) | Retrocede. |
| `CW` | Si, grados (1–360) | Gira en sentido horario. |
| `CCW` | Si, grados (1–360) | Gira en sentido antihorario. |
| `EMERGENCY` | No | Detiene los motores inmediatamente. |

Si el comando no admite `value`, se envia `null` o se omite. Si falta un valor
obligatorio o esta fuera de rango, el servidor responde `ERROR` con
`INVALID_COMMAND`.

## 8. Errores

| Codigo | Significado |
| --- | --- |
| `INVALID_CREDENTIALS` | Usuario o contraseña incorrectos. |
| `UNAUTHENTICATED` | Falta el token de sesion o no es valido. |
| `INVALID_TOKEN` | Token de turno desconocido o mal formado. |
| `TOKEN_EXPIRED` | Token de sesion o de turno caducado. |
| `NOT_YOUR_TURN` | El usuario no es el piloto activo. |
| `QUEUE_ALREADY_JOINED` | El usuario ya esta en la cola. |
| `QUEUE_EMPTY` | No hay usuarios en la cola. |
| `INVALID_COMMAND` | Comando o parametro de vuelo no valido. |
| `MALFORMED_MESSAGE` | JSON invalido o mensaje no interpretable. |
| `UNSUPPORTED_TYPE` | Tipo de mensaje desconocido. |
| `NOT_IMPLEMENTED` | Mensaje valido que todavia no tiene implementacion. |
| `MESSAGE_TOO_LARGE` | La linea supera los 64 KiB. |
| `DRONE_UNAVAILABLE` | No hay dron real ni simulador disponible. |
| `COMMAND_TIMEOUT` | El dron no respondio a tiempo. |
| `INTERNAL_ERROR` | Error inesperado del servidor. |

## 9. Tiempos y heartbeats

| Elemento | Valor |
| --- | --- |
| Timeout de peticion normal | 5 s |
| Timeout de `FLIGHT_ORDER` | 12 s |
| Timeout de comando al Tello | 10 s |
| Intervalo de `PING` | 15 s |
| Silencio maximo antes de cerrar | 45 s |
| Duracion del turno | 60 s |

El cliente envia `PING` cada 15 segundos y el servidor responde `PONG`. Si el
servidor no recibe ningun mensaje durante 45 segundos, cierra la conexion y
libera el turno si el usuario estaba pilotando. Un `PING` puede enviarse sin
token de sesion.

En la Fase 2 ya esta implementado el cierre por inactividad de 45 segundos. El
servidor no envia `PING`; es el cliente quien debe mantener viva la conexion.

## 10. Compatibilidad

Como el sobre no tiene campo `version`:

1. Solo se permiten cambios aditivos: añadir campos opcionales o nuevos tipos.
2. No se renombran, eliminan ni cambian de tipo campos existentes.
3. No se reutiliza un nombre de mensaje con otro significado.
4. Los valores de los enums distinguen mayusculas y minusculas.
5. El receptor debe ignorar campos desconocidos (`ignoreUnknownKeys = true`).
6. Un `type` desconocido responde `ERROR` con `UNSUPPORTED_TYPE`; no se cierra
   la conexion.
7. Cualquier cambio incompatible exige una nueva fase de negociacion y,
   probablemente, un campo de version.

## 11. Flujos

### Login

```text
Cliente                                      Servidor
  | AUTH_LOGIN {username, password} -----------> |
  | <------------------- AUTH_OK {sessionToken} |
  | <------------------------- ERROR {code}     |  (si falla)
```

### Cola y turno

```text
Cliente                                      Servidor
  | QUEUE_JOIN --------------------------------> |
  | <----------------- QUEUE_UPDATE {WAITING}   |
  | <----------------- QUEUE_UPDATE {posicion}  |
  | <----------------- TURN_GRANTED {turnToken} |
```

Al conceder el turno, los demas clientes reciben `QUEUE_UPDATE` con su nueva
posicion.

### Orden de vuelo

```text
Cliente                                      Servidor
  | FLIGHT_ORDER {turnToken, command} ---------> |
  |                              valida sesion   |
  |                              valida turno    |
  |                              envia UDP       |
  | <------------------- FLIGHT_RESULT {accepted} |
```

### Fin de turno

```text
Cliente                                      Servidor
  | TURN_RELEASE {turnToken} ------------------> |
  | <----------------- TURN_ENDED {RELEASED}     |
  | <----------------- TURN_GRANTED (siguiente)  |  (a otro cliente)
```

Si vence el temporizador, el servidor envia `TURN_ENDED` con `EXPIRED`. Si el
piloto se desconecta, envia `DISCONNECTED`.

## 12. Ejemplos

Login:

```json
{"type":"AUTH_LOGIN","requestId":"9f1c2f5e-7a4b-4f2e-9c1d-2b8a6e0f4d31","sessionToken":null,"payload":{"username":"hugo","password":"***"}}
```

Respuesta correcta:

```json
{"type":"AUTH_OK","requestId":"9f1c2f5e-7a4b-4f2e-9c1d-2b8a6e0f4d31","sessionToken":null,"payload":{"username":"hugo","sessionToken":{"value":"3d0f...","username":"hugo","issuedAtEpochMs":1764668400000,"expiresAtEpochMs":1764697200000}}}
```

Entrada en cola:

```json
{"type":"QUEUE_JOIN","requestId":"c2a1...","sessionToken":"3d0f...","payload":{}}
```

Actualizacion de cola:

```json
{"type":"QUEUE_UPDATE","requestId":"c2a1...","sessionToken":"3d0f...","payload":{"session":{"username":"hugo","state":"WAITING","queuePosition":2,"estimatedWaitSeconds":60,"sessionSecondsRemaining":null}}}
```

Concesion de turno:

```json
{"type":"TURN_GRANTED","requestId":null,"sessionToken":"3d0f...","payload":{"turnToken":{"value":"8b7e...","username":"hugo","issuedAtEpochMs":1764668460000,"expiresAtEpochMs":1764668520000,"sessionSeconds":60}}}
```

Orden de vuelo:

```json
{"type":"FLIGHT_ORDER","requestId":"5e9a...","sessionToken":"3d0f...","payload":{"turnToken":"8b7e...","command":"UP","value":50}}
```

Resultado:

```json
{"type":"FLIGHT_RESULT","requestId":"5e9a...","sessionToken":"3d0f...","payload":{"accepted":true,"command":"UP","droneResponse":"ok","error":null,"executedAtEpochMs":1764668470000}}
```

Telemetria:

```json
{"type":"TELEMETRY","requestId":null,"sessionToken":null,"payload":{"telemetry":{"batteryPercent":87,"heightCm":100,"temperatureC":62.0,"speedCmS":0.0,"capturedAtEpochMs":1764668471000}}}
```

Error:

```json
{"type":"ERROR","requestId":"5e9a...","sessionToken":null,"payload":{"error":{"code":"NOT_YOUR_TURN","message":"Solo el piloto activo puede enviar ordenes.","details":null}}}
```

## 13. Pendiente de revisar con Juan

- Nombres definitivos de los mensajes y de los campos.
- Confirmar el token de sesion en el sobre y el token de turno en el payload.
- Confirmar `FlightOrder` con `command` + `value` numerico.
- Confirmar el catalogo de errores.
- Confirmar la politica de heartbeat (15 s / 45 s).
- Confirmar que la telemetria se difunde a todos los clientes autenticados.
