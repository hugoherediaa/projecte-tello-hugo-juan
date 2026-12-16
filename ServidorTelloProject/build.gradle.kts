

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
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

tasks.named<JavaExec>("run") {
    workingDir = rootProject.projectDir
}

tasks.register<JavaExec>("telloDemo") {
    group = "application"
    description = "Prueba manual del cliente UDP del Tello (solo lectura por defecto)."
    mainClass.set("com.tello.missioncontrol.server.udp.TelloDemoKt")
    classpath = sourceSets["main"].runtimeClasspath
}

tasks.register<JavaExec>("createUser") {
    group = "application"
    description = "Genera un usuario. Con -PusersFile=ruta actualiza el fichero; sin ella imprime la entrada."
    mainClass.set("com.tello.missioncontrol.server.authentication.CreateUserToolKt")
    classpath = sourceSets["main"].runtimeClasspath
    standardInput = System.`in`

    providers.gradleProperty("usersFile").orNull?.let { usersFile ->
        systemProperty("tello.users.file", usersFile)
    }
}
