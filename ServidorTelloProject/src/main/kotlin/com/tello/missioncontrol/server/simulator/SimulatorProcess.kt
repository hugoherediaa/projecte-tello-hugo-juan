package com.tello.missioncontrol.server.simulator

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.io.Closeable
import java.io.IOException
import java.nio.file.Paths
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * Lanza el simulador en un JVM hijo con [ProcessBuilder], captura su salida
 * estandar y controla su ciclo de vida.
 *
 * El hijo imprime `SIMULATOR_READY ...` cuando ya escucha; [start] espera esa
 * linea o falla con la salida capturada.
 */
class SimulatorProcess(
    private val host: String = TelloSimulator.DEFAULT_HOST,
    private val commandPort: Int = TelloSimulator.DEFAULT_COMMAND_PORT,
    private val telemetryPort: Int = TelloSimulator.DEFAULT_TELEMETRY_PORT,
    private val stateIntervalMs: Long = TelloSimulator.DEFAULT_STATE_INTERVAL_MS,
    private val initialBatteryPercent: Int = TelloSimulator.DEFAULT_INITIAL_BATTERY,
    private val readyTimeoutMs: Long = DEFAULT_READY_TIMEOUT_MS,
    private val javaCommand: String = defaultJavaCommand(),
    private val classpath: String = System.getProperty("java.class.path"),
    private val mainClass: String = MAIN_CLASS,
) : Closeable {

    private val logger = LoggerFactory.getLogger(SimulatorProcess::class.java)
    private val output = CopyOnWriteArrayList<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var process: Process? = null

    @Volatile
    private var outputJob: Job? = null

    var actualCommandPort: Int = commandPort
        private set

    var actualTelemetryPort: Int = telemetryPort
        private set

    val isRunning: Boolean
        get() = process?.isAlive == true

    suspend fun start(): SimulatorProcess {
        if (process != null) return this

        val builder = ProcessBuilder(
            javaCommand,
            "-cp",
            classpath,
            mainClass,
            "--host=$host",
            "--command-port=$commandPort",
            "--telemetry-port=$telemetryPort",
            "--state-interval-ms=$stateIntervalMs",
            "--battery=$initialBatteryPercent",
        )
        builder.redirectErrorStream(true)

        val started = try {
            builder.start()
        } catch (exception: IOException) {
            throw SimulatorException(
                "No se pudo lanzar el simulador: ${exception.message}",
                exception,
            )
        }

        process = started
        outputJob = scope.launch { captureOutput(started) }

        awaitReady(started)
        return this
    }

    private suspend fun awaitReady(started: Process) {
        val deadline = System.currentTimeMillis() + readyTimeoutMs

        while (System.currentTimeMillis() < deadline) {
            val readyLine = output.firstOrNull { it.startsWith(READY_PREFIX) }
            if (readyLine != null) {
                parseReady(readyLine)
                logger.info("Simulador listo: {}", readyLine)
                return
            }

            if (!started.isAlive) {
                val exitCode = started.exitValue()
                val captured = recentOutput()
                close()
                throw SimulatorException(
                    "El simulador termino durante el arranque (codigo $exitCode). Salida:\n$captured",
                )
            }

            delay(READY_POLL_MS)
        }

        val captured = recentOutput()
        close()
        throw SimulatorException(
            "El simulador no respondio en $readyTimeoutMs ms. Salida:\n$captured",
        )
    }

    private fun captureOutput(started: Process) {
        try {
            started.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    output.add(line)
                    logger.info("[simulator] {}", line)
                }
            }
        } catch (exception: IOException) {
            logger.debug("Fin de la salida del simulador: {}", exception.message)
        }
    }

    private fun parseReady(line: String) {
        val fields = line.substringAfter(READY_PREFIX).trim()
            .split(' ')
            .mapNotNull { token ->
                val parts = token.split('=', limit = 2)
                if (parts.size == 2) parts[0] to parts[1] else null
            }
            .toMap()

        fields["command"]?.toIntOrNull()?.let { actualCommandPort = it }
        fields["telemetry"]?.toIntOrNull()?.let { actualTelemetryPort = it }
    }

    private fun recentOutput(): String =
        output.takeLast(MAX_ERROR_LINES).joinToString("\n").ifBlank { "(sin salida)" }

    override fun close() {
        val current = process ?: return
        process = null

        outputJob?.cancel()
        outputJob = null

        current.descendants().forEach { child -> runCatching { child.destroy() } }
        current.destroy()

        if (!current.waitFor(SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            current.descendants().forEach { child -> runCatching { child.destroyForcibly() } }
            current.destroyForcibly()
            current.waitFor(SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        }

        scope.cancel()
    }

    companion object {
        const val MAIN_CLASS = "com.tello.missioncontrol.server.simulator.SimulatorMainKt"
        const val DEFAULT_READY_TIMEOUT_MS = 10_000L

        private const val READY_PREFIX = "SIMULATOR_READY"
        private const val READY_POLL_MS = 50L
        private const val MAX_ERROR_LINES = 40
        private const val SHUTDOWN_TIMEOUT_SECONDS = 5L

        private fun defaultJavaCommand(): String {
            val windows = System.getProperty("os.name").lowercase().contains("win")
            val executable = if (windows) "java.exe" else "java"
            return Paths.get(System.getProperty("java.home"), "bin", executable).toString()
        }
    }
}
