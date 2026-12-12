import java.util.Properties
import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
}

// senha padrao da camera: camera.password no local.properties (fora do git); no GitHub vem do segredo CAMERA_PASSWORD
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":shared"))
    implementation(project(":core"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("org.bytedeco:javacv:1.5.11")
    implementation("org.bytedeco:ffmpeg:7.1-1.5.11:windows-x86_64")
    implementation("net.java.dev.jna:jna-platform:5.16.0")
}

compose.desktop {
    application {
        mainClass = "com.silas.simplecam.desktop.MainKt"
        // o jpackage precisa de um JDK completo (o JBR do Android Studio nao traz): COMPOSE_JAVA_HOME ou o JDK que roda o Gradle
        javaHome = System.getenv("COMPOSE_JAVA_HOME") ?: System.getProperty("java.home")
        jvmArgs += listOf(
            "-Dsimplecam.password=" + localProps.getProperty("camera.password", ""),
            "-Dsimplecam.version=" + providers.gradleProperty("simplecam.version").get(),
            "-Dsimplecam.build=" + (System.getenv("GITHUB_RUN_NUMBER") ?: "local"),
        )
        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Exe)
            packageName = "SimpleCam"
            packageVersion = providers.gradleProperty("simplecam.version").get()
        }
    }
}
