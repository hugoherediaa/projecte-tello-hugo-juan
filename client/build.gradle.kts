plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

kotlin {
    jvmToolchain(21)
}

application {
    mainClass.set("com.tello.missioncontrol.client.MainKt")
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

tasks.named<JavaExec>("run") {
    workingDir = rootProject.projectDir
    standardInput = System.`in`
}

tasks.register<JavaExec>("fakeServer") {
    group = "application"
    description = "Servidor TCP falso para probar la CLI del cliente (usuario juan / secreto)."
    mainClass.set("com.tello.missioncontrol.client.FakeControlServerMainKt")
    classpath = sourceSets["test"].runtimeClasspath
}
