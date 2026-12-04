

plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

kotlin {
    jvmToolchain(21)
}

application {
    mainClass.set("com.tello.missioncontrol.server.MainKt")
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.logback.classic)

    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}

tasks.register<JavaExec>("telloDemo") {
    group = "application"
    description = "Prueba manual del cliente UDP del Tello (solo lectura por defecto)."
    mainClass.set("com.tello.missioncontrol.server.udp.TelloDemoKt")
    classpath = sourceSets["main"].runtimeClasspath
}
