# Protocolo TCP — Tello Mission Control

Contrato de comunicacion entre el cliente y el servidor central. Es la
referencia comun para Hugo y Juan. Cualquier cambio debe acordarse y
documentarse aqui antes de implementarlo.

## 1. Alcance

- Transporte: TCP sobre TLS (`SSLServerSocket`) en el puerto 5001. Es el canal
  real y el unico que acepta `AUTH_LOGIN`.
- El puerto 5000 puede habilitarse como TCP plano para diagnostico local, pero
  esta desactivado por defecto y rechaza el login con `INVALID_COMMAND`.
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
| `sessionToken` | string | No | Token de sesion. Obligatorio en los mensajes protegidos; exento en `AUTH_LOGIN` y `PING`. |
| `payload` | object | Si | Contenido del mensaje. Si no hay datos, se envia `{}`. |

Los eventos asincronos del servidor (`TURN_GRANTED`, `QUEUE_UPDATE` espontaneo,
`TELEMETRY`, `TURN_ENDED` a terceros) llevan `requestId: null`. Las respuestas
directas repiten el `requestId` de la peticion.

En `AUTH_OK` el `sessionToken` del sobre va a `null`: el token real viaja dentro
del payload (`AuthResult.sessionToken`).

`sessionToken` y `turnToken` nunca se escriben en logs.

## 4. Sesion y tokens

### 4.1. Login

1. `AUTH_LOGIN` se envia **solo por TLS**, sin `sessionToken`.
2. Un login correcto devuelve `AUTH_OK` con un `SessionToken` UUID en el payload.
   El campo `sessionToken` del sobre de `AUTH_OK` va a `null`.
3. A partir de ese momento, el cliente incluye el valor del token en el campo
   `sessionToken` del sobre de todos los mensajes protegidos.
4. El username se recorta (`trim()`) y distingue mayusculas. La contraseña no se
   recorta.
5. Usuario desconocido y contraseña incorrecta devuelven el mismo
   `INVALID_CREDENTIALS`; el servidor no enumera usuarios.
6. Si el payload de `AUTH_LOGIN` no cumple el contrato, se responde
   `MALFORMED_MESSAGE` y **no** cuenta como intento fallido.
7. Username o contraseña vacios cuentan como intento fallido.

### 4.2. Intentos fallidos

- El servidor permite como maximo `auth.max.login.attempts` intentos fallidos
  por conexion (3 por defecto).
- En el tercer fallo responde `INVALID_CREDENTIALS` y cierra la conexion.
- Un login correcto reinicia el contador.
- Tras el cierre, el cliente debe abrir una conexion nueva para reintentar.

### 4.3. Binding y ciclo de vida del token de sesion

1. Cada token de sesion es un UUID ligado a una conexion y a un usuario.
2. Solo puede haber una sesion activa por usuario. Un login nuevo del mismo
   usuario revoca el token anterior y cierra la conexion anterior.
3. No se permite re-login en una conexion ya autenticada: responde
   `INVALID_COMMAND`.
4. El token caduca a las 8 horas por defecto (`session.token.ttl.seconds`) o al
   cerrarse la conexion.
5. Al desconectar se revoca el token.
6. Un token ausente, desconocido, revocado o usado desde otra conexion responde
   `UNAUTHENTICATED`. Un token caducado responde `TOKEN_EXPIRED`.
7. Los tokens viven en memoria: al reiniciar el servidor se pierden y el cliente
   debe volver a hacer login.

### 4.4. Token de turno

1. Cuando el usuario obtiene el turno, `TURN_GRANTED` entrega un `TurnToken`
   UUID independiente, valido durante 60 segundos.
2. `FLIGHT_ORDER` y `TURN_RELEASE` incluyen el token de turno en su payload y el
   token de sesion en el sobre.
3. El token de turno caduca a los 60 segundos o al liberar/cerrar el turno.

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

### Comportamiento actual

La autenticacion, la cola, el vuelo y la telemetria estan implementados:

| Mensaje recibido | Respuesta |
| --- | --- |
| `PING` | `PONG` con el mismo `requestId`. No requiere token. |
| `AUTH_LOGIN` por TLS | `AUTH_OK` o `ERROR` con `INVALID_CREDENTIALS`. |
| `AUTH_LOGIN` por TCP plano | `ERROR` con `INVALID_COMMAND`. |
| `AUTH_LOGIN` en conexion ya autenticada | `ERROR` con `INVALID_COMMAND`. |
| `AUTH_LOGIN` con payload invalido | `ERROR` con `MALFORMED_MESSAGE` (no cuenta como intento). |
| `QUEUE_JOIN` con token de sesion valido | `QUEUE_UPDATE` y, si queda primero, `TURN_GRANTED`. |
| `QUEUE_LEAVE` o `QUEUE_STATUS` con token valido | `QUEUE_UPDATE` con el estado resultante. |
| `TURN_RELEASE` con token de turno valido | `QUEUE_UPDATE` con el estado del usuario. |
| `FLIGHT_ORDER` con token de turno valido | `FLIGHT_RESULT` con el resultado del dron. |
| `FLIGHT_ORDER` sin dron disponible | `FLIGHT_RESULT` con `accepted=false` y `DRONE_UNAVAILABLE`. |
| `FLIGHT_ORDER` con token de turno desconocido | `ERROR` con `INVALID_TOKEN`. |
| `FLIGHT_ORDER` con token de turno de otro usuario o conexion | `ERROR` con `NOT_YOUR_TURN`. |
| Cualquier mensaje protegido sin token | `ERROR` con `UNAUTHENTICATED`. |
| Mensaje protegido con token caducado | `ERROR` con `TOKEN_EXPIRED`. |
| Mensaje protegido con token revocado, desconocido o de otra conexion | `ERROR` con `UNAUTHENTICATED`. |
| Tipos servidor → cliente enviados por el cliente | `ERROR` con `UNSUPPORTED_TYPE`. |
| Tipo que no existe | `ERROR` con `UNSUPPORTED_TYPE`. |
| JSON invalido | `ERROR` con `MALFORMED_MESSAGE` y `requestId: null`. |
| Mensaje sin `requestId` | `ERROR` con `MALFORMED_MESSAGE`. |
| Linea de mas de 64 KiB | `ERROR` con `MESSAGE_TOO_LARGE` y cierre. |
| 45 s sin actividad | Cierre de la conexion. |

`TELEMETRY` no responde a ninguna peticion: el servidor lo difunde como evento
espontaneo (`requestId` y `sessionToken` nulos) a todas las sesiones
autenticadas, como mucho una vez cada `telemetry.broadcast.interval.ms`
(500 ms por defecto). El cliente nunca envia `TELEMETRY`.

## 6. Payloads

### AUTH_LOGIN — `Credentials`

| Campo | Tipo | Obligatorio | Descripcion |
| --- | --- | --- | --- |
| `username` | string | Si | Nombre de usuario. |
| `password` | string | Si | Contraseña en claro. Solo se acepta por TLS. |

### AUTH_OK — `AuthResult`

| Campo | Tipo | Obligatorio | Descripcion |
| --- | --- | --- | --- |
| `username` | string | Si | Usuario autenticado. |
| `sessionToken` | `SessionToken` | Si | Token de sesion emitido. |

`SessionToken`: `value`, `username`, `issuedAtEpochMs`, `expiresAtEpochMs`.

El `sessionToken` del sobre de `AUTH_OK` es `null`; el token real viaja en
`payload.sessionToken`. El cliente debe guardar `payload.sessionToken.value` y
reenviarlo en el sobre de cada mensaje protegido.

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

Si el comando no admite `value`, se envia `null` o se omite. El servidor valida
el comando y lo ejecuta en el dron; el resultado viaja siempre en
`FLIGHT_RESULT`:

- `accepted=true` si el dron acepta la orden.
- `accepted=false` con `INVALID_COMMAND` si falta un valor obligatorio o esta
  fuera de rango.
- `accepted=false` con `DRONE_UNAVAILABLE` si no hay dron real ni simulador.
- `accepted=false` con `COMMAND_TIMEOUT` si el dron no responde.

Los errores de sesion o de turno si se devuelven como `ERROR`
(`UNAUTHENTICATED`, `INVALID_TOKEN`, `TOKEN_EXPIRED`, `NOT_YOUR_TURN`) antes de
llegar al dron.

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
| `INVALID_COMMAND` | Comando, parametro de vuelo o accion no valida en el estado actual. |
| `MALFORMED_MESSAGE` | JSON invalido o mensaje no interpretable. |
| `UNSUPPORTED_TYPE` | Tipo de mensaje desconocido. |
| `NOT_IMPLEMENTED` | Reservado; ya no se emite. |
| `MESSAGE_TOO_LARGE` | La linea supera los 64 KiB. |
| `DRONE_UNAVAILABLE` | No hay dron real ni simulador disponible. |
| `COMMAND_TIMEOUT` | El dron no respondio a tiempo. |
| `INTERNAL_ERROR` | Error inesperado del servidor. |

### Mapeo de errores de autenticacion

| Situacion | Codigo |
| --- | --- |
| Credenciales incorrectas o usuario desconocido | `INVALID_CREDENTIALS` |
| Tercer fallo de login | `INVALID_CREDENTIALS` y cierre de la conexion |
| Token ausente | `UNAUTHENTICATED` |
| Token desconocido o revocado | `UNAUTHENTICATED` |
| Token de otra conexion | `UNAUTHENTICATED` |
| Token caducado | `TOKEN_EXPIRED` |
| `AUTH_LOGIN` por canal plano | `INVALID_COMMAND` |
| Re-login en conexion autenticada | `INVALID_COMMAND` |
| Payload de `AUTH_LOGIN` malformado | `MALFORMED_MESSAGE` |

## 9. Tiempos y heartbeats

| Elemento | Valor |
| --- | --- |
| Timeout de peticion normal | 5 s |
| Timeout de `FLIGHT_ORDER` | 12 s |
| Timeout de comando al Tello | 10 s |
| Intervalo de `PING` | 15 s |
| Silencio maximo antes de cerrar | 45 s |
| Duracion del turno | 60 s |
| Difusion de `TELEMETRY` | 500 ms (`telemetry.broadcast.interval.ms`) |

El cliente envia `PING` cada 15 segundos y el servidor responde `PONG`. Si el
servidor no recibe ningun mensaje durante 45 segundos, cierra la conexion y
libera el turno si el usuario estaba pilotando. Un `PING` puede enviarse sin
token de sesion.

El cierre por inactividad de 45 segundos ya esta implementado. El servidor no
envia `PING`; es el cliente quien debe mantener viva la conexion.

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
Cliente (TLS)                                Servidor
  | AUTH_LOGIN {username, password} -----------> |
  |                              valida usuario  |
  |                              valida hash     |
  |                              emite UUID      |
  | <------------------- AUTH_OK {sessionToken} |
  | <------------------------- ERROR {code}     |  (si falla)
```

Reglas:

- El login solo se acepta por TLS.
- En el tercer fallo el servidor envia `INVALID_CREDENTIALS` y cierra.
- Un login nuevo del mismo usuario cierra la conexion anterior.
- Tras `AUTH_OK`, el cliente guarda `payload.sessionToken.value` y lo envia en
  el sobre de cada mensaje protegido.

### Mensaje protegido

```text
Cliente                                      Servidor
  | QUEUE_STATUS {sessionToken} --------------> |
  |                              valida token   |
  | <----------------- QUEUE_UPDATE / ERROR     |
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

El servidor valida la sesion y el token de turno antes de tocar el dron. Una
vez validado, el resultado de la ejecucion viaja siempre en `FLIGHT_RESULT`: un
fallo del dron no genera un mensaje `ERROR`.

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

Login por canal plano (rechazado):

```json
{"type":"ERROR","requestId":"9f1c...","sessionToken":null,"payload":{"error":{"code":"INVALID_COMMAND","message":"El login solo esta disponible sobre una conexion segura.","details":null}}}
```

Mensaje protegido sin token:

```json
{"type":"ERROR","requestId":"c2a1...","sessionToken":null,"payload":{"error":{"code":"UNAUTHENTICATED","message":"El mensaje QUEUE_STATUS requiere una sesion valida.","details":null}}}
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
{"type":"FLIGHT_RESULT","requestId":"5e9a...","sessionToken":null,"payload":{"accepted":true,"command":"UP","droneResponse":"ok","error":null,"executedAtEpochMs":1764668470000}}
```

Orden rechazada por falta de dron:

```json
{"type":"FLIGHT_RESULT","requestId":"5e9b...","sessionToken":null,"payload":{"accepted":false,"command":"LAND","droneResponse":null,"error":{"code":"DRONE_UNAVAILABLE","message":"No hay ningun dron disponible.","details":null},"executedAtEpochMs":1764668472000}}
```

Telemetria:

```json
{"type":"TELEMETRY","requestId":null,"sessionToken":null,"payload":{"telemetry":{"batteryPercent":87,"heightCm":100,"temperatureC":62.0,"speedCmS":0.0,"capturedAtEpochMs":1764668471000}}}
```

Error:

```json
{"type":"ERROR","requestId":"5e9a...","sessionToken":null,"payload":{"error":{"code":"NOT_YOUR_TURN","message":"Solo el piloto activo puede enviar ordenes.","details":null}}}
```

## 13. Estado del contrato

Cerrado en la Fase 5:

- Autenticacion con token de sesion ligado a la conexion y limite de intentos.
- TLS en 5001 y rechazo del login por el canal plano.
- Cola FIFO y turnos de 60 s con `TURN_GRANTED` y `TURN_ENDED`.
- `FLIGHT_ORDER` ejecutada contra el dron real o el simulador y respondida con
  `FLIGHT_RESULT`.
- Difusion de `TELEMETRY` a todas las sesiones autenticadas cada
  `telemetry.broadcast.interval.ms` (500 ms por defecto).
- Aterrizaje de seguridad al apagar el servidor si el dron esta en vuelo.

Pendiente para el cliente (Fase 5):

- Consumir `TELEMETRY` y habilitar los controles solo al piloto activo.

## 14. Checklist para el cliente

1. Conectar por TLS al puerto 5001 y validar el certificado del servidor.
2. Enviar `AUTH_LOGIN` con `requestId` y `Credentials`.
3. Guardar `payload.sessionToken.value` de `AUTH_OK`.
4. Incluir ese valor en `sessionToken` de cada mensaje protegido.
5. Enviar `PING` cada 15 s; no requiere token.
6. Si el servidor responde `TOKEN_EXPIRED` o `UNAUTHENTICATED` por un token
   revocado, reconectar y repetir el login.
7. No reutilizar el token en otra conexion: esta ligado a la conexion que lo
   obtuvo.
8. Tras tres fallos de login, abrir una conexion nueva para reintentar.
