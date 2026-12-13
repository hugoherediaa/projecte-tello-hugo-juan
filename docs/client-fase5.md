# Cliente: telemetria y controles — Fase 5 (Juan)

Esta guia describe lo que anade la Fase 5 al modulo `:client`: consumo de
telemetria, cuenta atras del turno, bloqueo de controles fuera del turno y un
panel de control en texto. La base de conexion, login, cola y vuelo esta en
[client-fase4.md](client-fase4.md).

## 1. Alcance

- Recepcion de `TELEMETRY` y publicacion en `ClientSnapshot` y en un flujo
  propio.
- Formato estable de la telemetria y aviso de muestras obsoletas.
- Cuenta atras de los 60 segundos de turno a partir de `TurnToken`.
- Bloqueo de ordenes de vuelo si no hay conexion, sesion, turno o si el turno
  ha caducado.
- Panel de control con conexion, estado, cola, turno, telemetria, ultimo vuelo
  y error.
- Configuracion por variables de entorno para probar contra el servidor y el
  dron real.
- Servidor falso con difusion de telemetria para pruebas manuales y tests.

## 2. Estructura

```text
client/src/main/kotlin/com/tello/missioncontrol/client/
├── ClientState.kt              ClientSnapshot (incluye turnSecondsRemaining)
├── Main.kt                     CLI: comandos, panel y bloqueo de vuelo
├── controls/
│   ├── ControlGate.kt          decide si se puede volar
│   ├── FlightController.kt     comandos y rangos
│   └── TurnCountdown.kt        segundos restantes del turno
├── telemetry/
│   ├── TelemetryStore.kt       ultima muestra recibida
│   └── TelemetryView.kt        formato y deteccion de datos obsoletos
└── ui/
    └── FlightControlPanel.kt   panel de texto del estado completo
```

`ClientSnapshot` incorpora `turnSecondsRemaining`, que se actualiza cada
segundo mientras el usuario pilota. El resto de campos ya existian en la
Fase 4.

## 3. Telemetria

El servidor difunde `TELEMETRY` como evento espontaneo (`requestId` y
`sessionToken` nulos) a todas las sesiones autenticadas, como mucho una vez
cada `telemetry.broadcast.interval.ms` (500 ms por defecto).

En el cliente:

- `TelloClient` guarda la muestra en `TelemetryStore` y en
  `ClientSnapshot.telemetry`.
- `client.telemetry` es un `StateFlow<Telemetry?>` para quien solo necesite la
  muestra.
- La CLI imprime una linea `[telemetria]` cuando cambia algun dato util,
  ignorando la marca de captura para no repetir muestras identicas.

`TelemetryView.format` produce:

```text
bat=82% altura=120cm temp=61.5C vel=12.0cm/s
```

Temperatura y velocidad se redondean a un decimal con `Locale.ROOT`. Si la
muestra tiene mas de 3 segundos (`TelemetryView.DEFAULT_MAX_AGE_MS`) se anade:

```text
bat=82% altura=120cm temp=61.5C vel=12.0cm/s (obsoleta, 4 s)
```

Una marca de tiempo futura cuenta como recien capturada (antiguedad 0). El
cliente nunca envia `TELEMETRY`.

## 4. Turno y controles

### Cuenta atras

`TurnCountdown` calcula los segundos restantes a partir de
`TurnToken.expiresAtEpochMs`; no depende de temporizadores locales:

| Metodo | Resultado |
| --- | --- |
| `remainingMillis(token)` | Milisegundos restantes, entre 0 y el turno completo. |
| `remainingSeconds(token)` | Segundos redondeados hacia arriba (1 ms → 1 s). |
| `isExpired(token)` | `true` en el instante exacto de caducidad o despues. |
| `format(token)` | `quedan 42 s`, `turno caducado` o `sin turno`. |

Un desfase de reloj hacia atras no alarga el turno: se limita a
`sessionSeconds`. Sin token, la cuenta atras es 0.

### ControlGate

`ControlGate.state(snapshot)` evalua en este orden:

| Comprobacion | Estado | Motivo que muestra la CLI |
| --- | --- | --- |
| Sin conexion | `DISCONNECTED` | `sin conexion con el servidor` |
| Sin usuario | `NOT_AUTHENTICATED` | `inicia sesion para volar` |
| No es el piloto o no hay token | `NOT_PILOTING` | `solo el piloto activo puede volar` |
| `TurnToken` caducado | `TURN_EXPIRED` | `el turno ha caducado` |
| Todo correcto | `ENABLED` | — |

`isEnabled(snapshot)` es el atajo booleano. La CLI consulta la puerta antes de
enviar `FLIGHT_ORDER`; si esta bloqueada no envia nada y muestra
`[bloqueado] <motivo>`.

## 5. Panel y CLI

El comando `panel` imprime `FlightControlPanel.render(client.state.value)`:

```text
=== Control de vuelo ===
Conexion    : conectada (juan)
Estado      : PILOTING
Cola        : pilotando
Turno       : juan, quedan 57 s
Telemetria  : bat=82% altura=120cm temp=61.5C vel=12.0cm/s
Ultima orden: UP aceptada (ok)
```

- `Conexion`: `conectada (usuario)` o `desconectada`.
- `Cola`: posicion y espera si el usuario esta en cola, `pilotando`,
  `fuera de la cola` o `sin conexion`.
- `Turno`: usuario y cuenta atras, o `sin turno`.
- `Telemetria`: muestra formateada, `sin datos` o aviso de obsoleta.
- `Ultima orden`: comando aceptado o rechazado con respuesta del dron o error.
- `Error`: solo si no es el mismo que ya aparece en la ultima orden.

La linea de estado anade la cuenta atras y se refresca cada segundo durante el
turno:

```text
[estado] conectado usuario=juan estado=PILOTING turno=juan quedan=58s
```

La telemetria no se repite en esa linea: tiene su propio canal `[telemetria]` y
aparece en el panel.

## 6. Configuracion por variables de entorno

Cada clave de `client.properties` se puede sobrescribir con una variable de
entorno en mayusculas, cambiando `.` y `-` por `_`. La variable tiene
precedencia sobre el fichero.

| Clave | Variable |
| --- | --- |
| `server.host` | `SERVER_HOST` |
| `server.port` | `SERVER_PORT` |
| `server.tls.enabled` | `SERVER_TLS_ENABLED` |
| `server.tls.port` | `SERVER_TLS_PORT` |
| `server.tls.truststore` | `SERVER_TLS_TRUSTSTORE` |
| `server.tls.truststore.password` | `SERVER_TLS_TRUSTSTORE_PASSWORD` |
| `client.connect.timeout.ms` | `CLIENT_CONNECT_TIMEOUT_MS` |
| `client.request.timeout.ms` | `CLIENT_REQUEST_TIMEOUT_MS` |
| `client.flight.timeout.ms` | `CLIENT_FLIGHT_TIMEOUT_MS` |
| `client.heartbeat.interval.seconds` | `CLIENT_HEARTBEAT_INTERVAL_SECONDS` |

Ejemplo contra el servidor real con TLS:

```powershell
$env:SERVER_HOST = "192.168.1.50"
$env:SERVER_TLS_ENABLED = "true"
$env:SERVER_TLS_TRUSTSTORE = "C:\tello\client-truststore.p12"
$env:SERVER_TLS_TRUSTSTORE_PASSWORD = "cambioit"
.\gradlew.bat :client:run
```

Las propiedades no versionadas (keystores, certificados y contrasenas locales)
estan en `.gitignore`.

## 7. Uso con el servidor falso

```powershell
.\gradlew.bat :client:fakeServer --args="5000"
```

En otra terminal:

```powershell
$env:TELLO_PASSWORD = "secreto"
.\gradlew.bat :client:run --args="--user juan"
```

Credenciales: `juan` / `secreto`. El servidor concede el turno poco despues de
`join`, responde a `FLIGHT_ORDER` y difunde telemetria sintetica cada 500 ms
solo a las sesiones autenticadas.

Comandos de la CLI:

```text
connect | login <usuario> | join | leave | status | release
takeoff | land | emergency
up|down|left|right|forward|back <cm>    (20-500 cm)
cw|ccw <grados>                          (1-360)
panel | telemetry | help | quit | exit
```

## 8. Tests

| Test | Cobertura |
| --- | --- |
| `TelemetryViewTest` | Formato, redondeo, antiguedad y limite de obsolescencia. |
| `TurnCountdownTest` | Inicio, avance, caducidad exacta y desfases de reloj. |
| `ControlGateTest` | Todos los bloqueos y el limite de caducidad del turno. |
| `FlightControlPanelTest` | Panel completo, cola, desconexion, errores y telemetria obsoleta. |
| `TelloClientIntegrationTest` | Telemetria recibida, solo tras login, y cuenta atras viva. |
| `Phase5FlowIntegrationTest` | Flujo completo: bloqueo, turno, telemetria, orden, panel y liberacion. |

```powershell
.\gradlew.bat :client:test
```

## 9. Limitaciones actuales

- No hay reconexion automatica; si se cae la conexion hay que reiniciar el
  cliente.
- La interfaz sigue siendo una CLI; los controles graficos no forman parte de
  esta fase.
- Al caducar el turno el cliente bloquea las ordenes, pero no ordena un
  aterrizaje automatico: el servidor aterriza al apagarse y decide el fin de
  turno. Esta pendiente acordar con Hugo si debe aterrizar al expirar o
  liberar el turno.
- La telemetria depende de que el servidor tenga arrancado `DroneRuntime`; sin
  dron ni simulador no llegan muestras y el panel muestra `sin datos`.
