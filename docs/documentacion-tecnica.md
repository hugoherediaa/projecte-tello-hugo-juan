# Documentació tècnica — Tello Mission Control Hub

> **Estat:** document basat en la implementació i configuració actual del repositori. L’OpenAPI complet és a [`openapi/openapi.yaml`](../openapi/openapi.yaml). Per a aquesta entrega s’han de contrastar els detalls amb els criteris de l’enunciat del curs.

## 1. Objectiu i arquitectura

Tello Mission Control Hub permet autenticar clients, gestionar una cua FIFO de pilots, enviar ordres a un DJI Tello o al simulador i consultar l’estat del sistema. El repositori es divideix en tres mòduls Gradle: `:client` (CLI i connexió), `:server` (lògica central) i `:shared` (models i protocol serialitzable). El servidor també exposa una API HTTP de consulta.

```mermaid
flowchart LR
  subgraph C[Procés client Kotlin]
    CLI[CLI / TelloClient]
    CH[ControlChannel\nlectura + heartbeat + requestId]
    CLI --> CH
  end
  subgraph S[Procés servidor Kotlin]
    TCP[TcpServer]
    CS[Corrutina ClientSession\nper connexió]
    D[MessageDispatcher]
    TM[TurnManager\nMutex + cua FIFO]
    API[HttpServer\npool fix de 4 fils]
    TS[TelemetryService / Broadcaster]
    TCP --> CS --> D
    D --> TM
    API --> TM
    API --> TS
  end
  subgraph DR[Dron real o procés simulador]
    CMD[Comandes SDK]
    TEL[Estat del dron]
  end
  CH -- TCP/TLS :5001\nJSON per línies --> TCP
  CH -. TCP pla :5000\nlogin rebutjat per defecte .-> TCP
  D -- ordre validada --> CMD
  CMD -- UDP :8889\ncomanda / resposta --> D
  TEL -- UDP :8890\ntelemetria --> TS
  API -- HTTP :8080\nGET /api/v1/* --> REST[Consumidor local]
```

El canal de control és TCP sobre TLS. HTTP és un servei separat, només de lectura; UDP s’utilitza entre servidor i Tello/simulador. El simulador emula el protocol UDP del Tello sobre `127.0.0.1`. En mode `auto`, el runtime intenta el dron real i, si no el detecta, inicia el simulador.

## 2. Fluxos i concurrència

En arrencar, `Main` carrega configuració i usuaris, construeix els serveis, inicia l’API, prepara el runtime del dron i llança els listeners TCP. `TcpServer` accepta connexions i crea una corrutina `ClientSession` per cadascuna. Aquesta llegeix línies delimitades, valida el missatge i el delega al `MessageDispatcher`. El client manté un bucle de lectura d’esdeveniments i envia `PING` periòdics; el `RequestTracker` correlaciona respostes pel `requestId`.

`TurnManager` manté un únic pilot actiu. `transitionMutex` serialitza operacions completes de cua i canvi de torn; `Mutex` protegeix la referència al pilot. Els temporitzadors de torn alliberen el control al cap de 60 segons; una desconnexió també allibera el torn. Els enviaments de notificacions es fan fora del `Mutex` de l’estat per reduir el bloqueig causat per clients lents. La telemetria es publica com a estat compartit i el broadcaster l’envia als clients autenticats segons l’interval configurat.

El servidor HTTP usa quatre fils fixos. Les lectures que depenen de crides suspeses estan limitades per timeout; `/telemetry` llegeix la mostra més recent sense consultar directament el controlador UDP. Això separa les peticions HTTP del cicle de vida del dron.

## 3. API REST — OpenAPI

La definició normativa és [`openapi/openapi.yaml`](../openapi/openapi.yaml), OpenAPI 3.0.3. URL local per defecte: `http://127.0.0.1:8080/api/v1`. Les respostes són JSON UTF-8 amb `Cache-Control: no-store`; l’API no requereix autenticació i no exposa tokens ni identificadors interns de connexió.

| Operació | Funció i resposta principal |
| --- | --- |
| `GET /queue` | Pilot actiu i cua FIFO; `activePilot` pot ser `null`; posició de la cua comença a 1. |
| `GET /history?limit=N` | Historial recent de torns tancats; `limit` per defecte 50, rang 1–200 per defecte. Historial en memòria. |
| `GET /telemetry` | Última mostra, mode del runtime, antiguitat i indicador `available`; si no hi ha mostra retorna `200` i `available:false`. |

Errors comuns: `400 INVALID_QUERY` per límit invàlid, `404 NOT_FOUND`, `405 METHOD_NOT_ALLOWED`, `500 INTERNAL_ERROR` i `503 SERVICE_UNAVAILABLE` per timeout de consulta. Les rutes són només GET. El servidor HTTP escolta a loopback per defecte; exposar-lo a altres interfícies requereix una decisió explícita i proteccions addicionals.

## 4. Protocol de control TCP/TLS

El format és JSON compacte UTF-8, un objecte per línia acabat en `\n` (s’accepta `\r\n` en lectura). La mida màxima és 64 KiB. TLS encapsula el mateix framing. El sobre compartit conté `type`, `requestId`, `sessionToken` i `payload`; les respostes directes repeteixen `requestId`, mentre que els esdeveniments espontanis poden portar-lo a `null`.

Flux habitual:

1. Client envia `AUTH_LOGIN` amb usuari i contrasenya per TLS. El servidor respon `AUTH_OK` amb un token de sessió dins del payload.
2. El client envia `QUEUE_JOIN`; rep `QUEUE_UPDATE` i, quan és el primer, `TURN_GRANTED` amb token de torn.
3. Per volar envia `FLIGHT_ORDER` amb token de sessió al sobre i token de torn, ordre i valor al payload. Resposta: `FLIGHT_RESULT`.
4. Allibera amb `TURN_RELEASE`; el torn també acaba per expiració o desconnexió.

Missatges de client principals: `AUTH_LOGIN`, `QUEUE_JOIN`, `QUEUE_LEAVE`, `QUEUE_STATUS`, `TURN_RELEASE`, `FLIGHT_ORDER`, `PING`. Missatges de servidor: `AUTH_OK`, `QUEUE_UPDATE`, `TURN_GRANTED`, `TURN_ENDED`, `FLIGHT_RESULT`, `PONG`, `ERROR` i esdeveniments `TELEMETRY`. Els missatges protegits requereixen token de sessió vàlid; `PING` i `AUTH_LOGIN` n’estan exempts. Timeout d’inactivitat TCP: 45 s; heartbeat del client: cada 15 s. Límit d’intents d’autenticació: 3 per connexió.

Els tokens de sessió i de torn són UUID diferents i queden vinculats a usuari/connexió; el token de torn dura 60 s per defecte. Ordres de moviment (`UP`, `DOWN`, `LEFT`, `RIGHT`, `FORWARD`, `BACK`) accepten 20–500 cm; gir (`CW`, `CCW`) 1–360 graus. `TAKEOFF`, `LAND` i `EMERGENCY` no necessiten valor. Errors d’autorització com `UNAUTHENTICATED`, `TOKEN_EXPIRED` o `NOT_YOUR_TURN` es retornen com `ERROR`; errors d’execució del dron es representen en `FLIGHT_RESULT` rebutjat.

## 5. Protocol UDP del Tello

El servidor envia ordres de text ASCII al port UDP 8889 i espera una resposta UDP del Tello, per exemple `ok`, una lectura o un error. En iniciar el controlador envia `command` per entrar al mode SDK. Un `Mutex` serialitza ordres perquè el dron processa una ordre cada vegada; es deixa una pausa entre ordres. Els timeouts configurats al controlador són de fins a 5 s per a ordres ordinàries i 20 s per a enlairar/aterrar.

El receptor escolta el port UDP 8890 i interpreta paquets d’estat separats per `;`, amb camps com `bat`, `h`, `templ`, `temph` i `vgx/vgy/vgz`. Publica la mostra normalitzada de bateria, altura, temperatura i velocitat. UDP no garanteix lliurament ni retransmissió: si una resposta no arriba, l’ordre acaba amb timeout i el resultat es comunica al client. El simulador implementa aquests ports i missatges per fer proves sense aeronau.

## 6. Decisions de seguretat

- **TLS obligatori per al login:** protegeix credencials i tokens en trànsit. El port pla 5000 està desactivat per defecte i, encara que s’activi, no admet login.
- **Credencials:** cada contrasenya es desa amb salt aleatori individual de 16 bytes i SHA-256; la comparació del hash usa `MessageDigest.isEqual`. Aquest és el mecanisme implementat i no és un KDF resistent a força bruta com Argon2/bcrypt/PBKDF2.
- **Tokens vinculats a connexió:** token de sessió i token de torn separats; la connexió nova del mateix usuari revoca l’anterior. Els tokens no s’han d’incloure en logs ni en documentació.
- **Límits de protocol:** límit de línia i timeout d’inactivitat redueixen consum il·limitat de recursos. El servidor limita intents de login.
- **API local:** no té autenticació; loopback és l’abast segur previst per defecte. L’historial i sessions són volàtils i es perden en reiniciar.
- **Certificat local:** el certificat de desenvolupament cobreix `localhost` i `127.0.0.1`; per a ús des d’un altre ordinador cal certificat amb el nom/IP utilitzat pel client i distribuir el certificat de confiança.

## 7. Instal·lació i proves

### Requisits

JDK 21, PowerShell a Windows o Bash a Linux/macOS, i Gradle Wrapper inclòs. Per a prova real, connectar l’ordinador servidor a la xarxa Wi‑Fi del Tello; per a prova funcional sense dron s’utilitza el simulador.

### Preparar i arrencar

Des de l’arrel del repositori, generar els certificats locals si `config/` no els conté:

```powershell
.\scripts\generate-dev-certs.ps1
.\gradlew.bat :server:run
```

El script genera el keystore del servidor i el truststore del client. Per defecte, el servidor llegeix `server.tls.keystore.password=changeit` de `server.properties` i el client llegeix `server.tls.truststore.password=changeit` de `client.properties`; tots dos es poden sobrescribir amb `SERVER_TLS_KEYSTORE_PASSWORD` i `SERVER_TLS_TRUSTSTORE_PASSWORD`. Si es canvia la contrasenya, cal actualitzar les dues configuracions o definir les variables d’entorn. Per forçar simulador: `$env:TELLO_MODE = "simulator"`; per dron real: `$env:TELLO_MODE = "real"` i comprovar que el Tello és accessible a `192.168.10.1`.

En una segona terminal, des de l’arrel:

```powershell
$env:TELLO_PASSWORD = "demo"
.\gradlew.bat :client:run --args="--user demo" --console=plain
```

Al client, l’usuari `demo` ja queda autenticat en arrencar. Després: `join`, consultar `status`; quan s’atorgui el torn, provar ordres i després `release`. Utilitzar `takeoff` només amb el dron real en una zona segura i amb supervisió.

### Usuaris de prova

El repositori inclou l’usuari local `demo` amb contrasenya `demo` a `users.json`:

| Usuari | Contrasenya | Ús |
| --- | --- | --- |
| `demo` | `demo` | Compte de desenvolupament inclòs a `users.json` |

Aquesta credencial és només per a proves locals. `users.json` no desa la contrasenya en clar: desa un salt individual i un hash SHA-256.

Per crear un usuari nou des de l’arrel:

```powershell
$env:TELLO_USER_PASSWORD = "laMevaContrasenya"
.\gradlew.bat :server:createUser -PusersFile=ServidorTelloProject/src/main/resources/users.json --console=plain
```

Quan demani `Usuari:`, escriure el nom desitjat. Després cal reiniciar el servidor perquè carregui el `users.json` actualitzat. Si s’elimina l’usuari `demo`, cal actualitzar també la configuració `Cliente Demo` o les ordres de login.

### Verificació automàtica i API

```powershell
.\gradlew.bat test
```

Les proves cobreixen protocol, sessions TLS/TCP, autenticació, cua, tokens, simulador/UDP, telemetria i API; aquest document no afirma que s’hagin executat en el moment de la redacció.

```powershell
curl.exe http://127.0.0.1:8080/api/v1/queue
curl.exe "http://127.0.0.1:8080/api/v1/history?limit=20"
curl.exe http://127.0.0.1:8080/api/v1/telemetry
```

La telemetria pot aparèixer com a no disponible fins que arribi una mostra. Si l’autodetecció no troba el Tello, comprovar els logs del runtime i si s’ha iniciat el simulador. Els certificats locals i la configuració de `config/` són específics de cada màquina i no es versionen.

---

**Limitacions conegudes:** la API no té autenticació; el registre d’usuaris és carregat des del recurs `users.json`; l’historial és en memòria; el protocol no negocia una versió explícita; UDP pot perdre datagrames. Abans d’una publicació fora de l’entorn docent cal revisar gestió de secrets, contrasenyes, exposició de xarxa i certificat TLS.
