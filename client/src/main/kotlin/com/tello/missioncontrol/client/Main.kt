package com.tello.missioncontrol.client

fun main() {
    val config = ClientConfig.load()

    println("Tello Mission Control - cliente")
    println("Servidor: ${config.serverHost}:${config.serverPort} | TLS: ${config.tlsEnabled}")
    println("Fase 1: estructura preparada; sin conexion todavia.")
}