# Tello Mission Control Hub

Sistema cliente-servidor en Kotlin para controlar un dron DJI Tello real o un
simulador local. El servidor gestiona usuarios, turnos, cola FIFO, telemetria,
API REST y comunicacion UDP con el dron; el cliente ofrece una CLI que se
conecta al servidor mediante TCP/TLS.

Modulos Gradle:

- `:server` (`ServidorTelloProject/`): servidor TCP/TLS, autenticacion, cola de
  turnos, API REST, telemetria y conexion UDP con Tello real o simulador.
- `:client` (`client/`): cliente TCP/TLS con CLI interactiva.
- `:shared`: modelos y protocolo comunes.

## Requisitos

- JDK 21 (Gradle usa el toolchain del proyecto).
- No hace falta instalar Gradle: incluye el wrapper `gradlew` / `gradlew.bat`.
- Opcional: IntelliJ IDEA con el proyecto abierto como proyecto Gradle.

## Puesta en marcha rapida

### 1. Generar los certificados TLS locales

Cada maquina debe generar sus propios ficheros en `config/`; no se suben a Git
(`config/*.p12` y `config/*.cer` estan ignorados). En Windows:

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\generate-dev-certs.ps1
```

En Linux, macOS o Git Bash:

```bash
bash scripts/generate-dev-certs.sh
```

El script crea:

- `config/tello-keystore.p12`: keystore del servidor.
- `config/client-truststore.p12`: truststore del cliente con el certificado.
- `config/tello-server.cer`: certificado publico exportado.

Usa la contrasena local `changeit`, valida para desarrollo y con
`CN=localhost` y SAN `localhost`/`127.0.0.1`. Los valores por defecto del
servidor y del cliente ya apuntan a estos ficheros y a esta contrasena.

### 2. Arrancar el servidor

Desde la raiz del proyecto, en Windows:

```powershell
.\gradlew.bat :server:run
```

En Linux/macOS:

```bash
./gradlew :server:run
```

Sin variables de entorno adicionales, el servidor usa:

- TLS en `0.0.0.0:5001`.
- API REST en `http://127.0.0.1:8080/api/v1`.
- Dron habilitado con `tello.mode=auto`: si detecta el Tello real en
  `192.168.10.1:8889` lo usa; si no responde, arranca el simulador local.

Para forzar un modo concreto:

```powershell
$env:TELLO_MODE = "simulator"
.\gradlew.bat :server:run
```

```powershell
$env:TELLO_MODE = "real"
.\gradlew.bat :server:run
```

En Linux/macOS basta con `TELLO_MODE=simulator ./gradlew :server:run`.

En IntelliJ, tras enlazar/recargar el proyecto Gradle, estan disponibles las
configuraciones portables de la carpeta `.run/`:

- `Servidor Simulador`: fuerza `TELLO_MODE=simulator`.
- `Servidor Tello Real`: fuerza `TELLO_MODE=real`.
- `Cliente Demo`: arranca la CLI con el usuario `demo`.

Todas usan rutas relativas a la raiz del proyecto y los valores por defecto.

### 3. Arrancar el cliente

Con el servidor ya iniciado, abre otra terminal en la raiz del proyecto. En
Windows PowerShell:

```powershell
$env:TELLO_PASSWORD = "demo"
.\gradlew.bat :client:run --args="--user demo" --console=plain
```

En Linux/macOS:

```bash
TELLO_PASSWORD=demo ./gradlew :client:run --args="--user demo" --console=plain
```

Tambien puedes usar la configuracion `Cliente Demo` de IntelliJ.

Al conectar debe aparecer algo similar a:

```text
Conectado a 127.0.0.1:5001 (TLS=true)
Sesion iniciada como demo.
>
```

Comandos utiles de la CLI:

```text
join
takeoff
up 50
land
release
quit
```

Recuerda aterrizar (`land`) antes de cerrar el cliente o el servidor. No hay
watchdog que aterrice automaticamente si se pierde la conexion o caduca el
turno.

## Configuracion por defecto

Los valores de `server.properties` y `client.properties` estan alineados para
que servidor y cliente conecten sin configuracion manual.

### Servidor

| Propiedad | Valor por defecto | Variable de entorno |
| --- | --- | --- |
| `server.tls.enabled` | `true` | `SERVER_TLS_ENABLED` |
| `server.tls.port` | `5001` | `SERVER_TLS_PORT` |
| `server.tcp.plain.enabled` | `false` | `SERVER_TCP_PLAIN_ENABLED` |
| `server.tls.keystore.path` | `config/tello-keystore.p12` | `SERVER_TLS_KEYSTORE_PATH` |
| `server.tls.keystore.password` | `changeit` | `SERVER_TLS_KEYSTORE_PASSWORD` |
| `server.drone.enabled` | `true` | `SERVER_DRONE_ENABLED` |
| `tello.mode` | `auto` | `TELLO_MODE` |
| `server.api.port` | `8080` | `SERVER_API_PORT` |

`tello.mode` admite `auto`, `simulator` o `real`.

### Cliente

| Propiedad | Valor por defecto | Variable de entorno |
| --- | --- | --- |
| `server.host` | `127.0.0.1` | `SERVER_HOST` |
| `server.tls.enabled` | `true` | `SERVER_TLS_ENABLED` |
| `server.tls.port` | `5001` | `SERVER_TLS_PORT` |
| `server.tls.truststore` | `config/client-truststore.p12` | `SERVER_TLS_TRUSTSTORE` |
| `server.tls.truststore.password` | `changeit` | `SERVER_TLS_TRUSTSTORE_PASSWORD` |

La contrasena `changeit` es solo para el entorno local de desarrollo. Si
regeneras los certificados con otra contrasena, actualiza las propiedades o
define las variables de entorno correspondientes.

Las rutas relativas de configuracion se resuelven desde el directorio actual
hacia la raiz del proyecto, por lo que funcionan tanto desde la raiz como desde
los submodulos.

## Usar el Tello real

1. Enciende el Tello y espera a que termine de arrancar.
2. Conecta el PC a la red Wi-Fi `TELLO-XXXXXX`.
3. Cierra la app oficial del Tello y cualquier otro proceso que use el dron.
4. Arranca el servidor con `TELLO_MODE=real` (o `auto` para usarlo solo si
   responde).
5. Arranca el cliente y ejecuta `join`, `takeoff`, las ordenes de vuelo,
   `land`, `release` y `quit`.

Conexiones implicadas:

```text
Cliente  --TCP/TLS 127.0.0.1:5001-->  Servidor
Servidor --UDP 192.168.10.1:8889---->  Tello (comandos)
Servidor <--UDP 8890------------------  Tello (telemetria)
```

Si no llega telemetria, permite UDP `8890` en el Firewall de Windows. Si el
servidor arranca con `TELLO_MODE=real` y no encuentra el dron, seguira
funcionando sin telemetria; usa `TELLO_MODE=auto` o `simulator` para trabajar
sin dron fisico.

## Solucion de problemas

- **Falta el keystore o el truststore**: ejecuta el script de certificados.
  Debe existir tanto `config/tello-keystore.p12` como
  `config/client-truststore.p12`.
- **Error de handshake TLS**: regenera los certificados con el script para que
  el truststore contenga exactamente el certificado del keystore actual.
- **El cliente no conecta**: comprueba que el servidor este arrancado y
  escuchando en TLS `5001`. Ambos usan TLS por defecto.
- **Error de `serializer()` en IntelliJ**: enlaza/recarga el proyecto Gradle y
  ejecuta con Gradle o con las configuraciones `.run/`.
- **La CLI no lee la entrada con Gradle**: usa `--console=plain`, como en el
  ejemplo, o lanza `Cliente Demo` desde IntelliJ.

## Tests

```powershell
.\gradlew.bat test
```

o, en Linux/macOS:

```bash
./gradlew test
```
