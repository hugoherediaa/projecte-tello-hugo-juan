# projecte-tello-hugo-juan

## Documentación de la Fase 1

- [Arquitectura y responsabilidades](docs/architecture.md)
- [Protocolo TCP](docs/protocol.md)
- [Flujo de trabajo Git](docs/git-workflow.md)
- [Guía de inicio del cliente (Juan)](docs/client-fase1.md)

El módulo Gradle `:server` se corresponde con la carpeta `ServidorTelloProject/`.
El módulo `:shared` contiene los modelos y el contrato común. El módulo del
cliente se creará en la fase de Juan.

## Hugo 
— Servidor Central y seguridad
# Responsable del núcleo del servidor
# Fase 1. Preparación y arquitectura
- Crear la estructura inicial del servidor Kotlin.
- Configurar las dependencias necesarias.
- Preparar la estructura de paquetes.
- Definir los modelos de datos compartidos.
- Establecer el protocolo de comunicación TCP.
- Crear las ramas de Git y establecer las reglas de integración.
# Resultado: estructura inicial del servidor y contrato de comunicación acordado.
# Fase 2. Servidor TCP
- Implementar el servidor TCP mediante sockets.
- Gestionar conexiones simultáneas de clientes.
- Crear una corrutina para atender cada conexión.
- Implementar la recepción de mensajes de los clientes.
- Implementar el envío de respuestas.
- Gestionar desconexiones inesperadas.
- Mantener las conexiones abiertas mientras el cliente esté conectado.
# Resultado: varios clientes pueden conectarse al servidor y comunicarse con él.
# Fase 3. Autenticación y seguridad
- Implementar el registro o carga de usuarios desde un fichero o base de datos local.
- Implementar validación de usuario y contraseña.
- Almacenar contraseñas con SHA-256 y salt.
- Configurar SSLServerSocket.
- Garantizar que el tráfico TCP esté cifrado.
- Crear y gestionar tokens UUID.
- Validar los tokens antes de aceptar órdenes de vuelo.
# Resultado: los usuarios pueden autenticarse y solamente el piloto autorizado puede enviar órdenes.
# Fase 4. Gestión de turnos y concurrencia
# Esta es una de las partes más importantes del proyecto.
- Crear la cola FIFO de usuarios.
- Gestionar quién tiene actualmente el control del dron.
- Implementar exclusión mutua mediante Mutex y/o Channel.
- Hacer que los usuarios esperen de forma asíncrona.
- Entregar el control al siguiente usuario cuando termine el turno actual.
- Implementar el tiempo máximo de sesión de 60 segundos.
- Invalidar el token al terminar el turno.
- Gestionar las desconexiones de usuarios que estén esperando o pilotando.
# Resultado: varios clientes pueden solicitar el control, pero solamente uno puede pilotar a la vez.
# Fase 5. Integración de la API REST
- Diseñar junto con el programador 2 el contrato OpenAPI.
- Implementar el servidor HTTP con com.sun.net.httpserver.HttpServer.
- Crear GET /api/v1/queue.
- Crear GET /api/v1/history.
- Crear GET /api/v1/telemetry.
- Devolver los datos en formato JSON.
- Consultar los datos reales del gestor de turnos y del sistema de telemetría.
Resultado: cualquier herramienta externa puede consultar el estado del sistema.

## Juan — Comunicación UDP, dron y cliente
# Responsable de la comunicación con el dron y la aplicación cliente
# Fase 1. Preparación y arquitectura
- Crear la estructura del proyecto cliente Kotlin.
- Preparar los paquetes de comunicación.
- Definir los modelos de mensajes que utilizará el cliente.
- Acordar con el programador 1 el protocolo TCP.
- Preparar la configuración de conexión con el servidor.
# Resultado: estructura inicial del cliente y definición de mensajes compartidos.
# Fase 2. Comunicación UDP con el dron
- Implementar el cliente UDP del servidor.
- Crear el socket UDP para enviar órdenes al puerto 8889.
- Implementar el envío de comandos del Tello.
- Crear la recepción continua de telemetría por el puerto 8890.
- Interpretar las respuestas del dron.
- Gestionar errores y tiempos de espera.
- Preparar una interfaz interna para que el servidor pueda enviar órdenes sin conocer los detalles de UDP.
# Resultado: el servidor puede comunicarse con el dron real o simulado.
# Fase 3. Detección automática y simulador
- Implementar la comprobación de conexión con el Tello en 192.168.10.1.
- Configurar el modo real cuando el dron responda.
- Configurar el modo simulación cuando no responda.
- Lanzar el simulador UDP mediante ProcessBuilder.
- Capturar su salida estándar.
- Gestionar errores durante el arranque.
- Implementar el cierre correcto del proceso al apagar el servidor.
# Resultado: el sistema puede funcionar automáticamente con un dron real o con un simulador.
# Fase 4. Aplicación cliente TCP
- Implementar la conexión TCP/TLS con el servidor.
- Implementar el inicio de sesión.
- Enviar las credenciales de autenticación.
- Recibir las respuestas del servidor.
- Implementar el envío de solicitudes para entrar en la cola.
- Recibir el estado del usuario: observador o piloto activo.
- Recibir el token UUID cuando se conceda el turno.
- Implementar el envío de órdenes de vuelo acompañadas del token.
- Implementar la liberación voluntaria del turno.
- Gestionar la desconexión del cliente.
# Resultado: el cliente puede conectarse, autenticarse y solicitar el control del dron.
# Fase 5. Telemetría y control del cliente
- Recibir la telemetría que envía el servidor.
- Mostrar batería, altura, temperatura y velocidad.
- Mostrar si el usuario está esperando o pilotando.
- Mostrar la posición del usuario en la cola.
- Preparar los controles de vuelo.
- Deshabilitar los controles cuando el usuario no sea el piloto activo.
- Mostrar el tiempo restante de los 60 segundos de sesión.
Resultado: el usuario puede observar el dron y pilotarlo cuando tenga autorización.


TelloMissionControlHub/
│
├── server/
│   ├── tcp/
│   ├── security/
│   ├── authentication/
│   ├── queue/
│   ├── udp/
│   ├── telemetry/
│   ├── api/
│   ├── simulator/
│   └── watchdog/
│
├── client/
│   ├── tcp/
│   ├── authentication/
│   ├── commands/
│   ├── telemetry/
│   └── controls/
│
├── shared/
│   ├── models/
│   └── protocol/
│
├── openapi/
│   └── openapi.yaml
│
├── docs/
│
└── README.md