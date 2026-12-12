import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// senha padrao da camera: camera.password no local.properties (fora do git); no GitHub vem do segredo CAMERA_PASSWORD
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

// versao em gradle.properties (simplecam.version); o numero do build vem do GitHub Actions (local = "local")
val appVersion = providers.gradleProperty("simplecam.version").get()
val buildNumber = System.getenv("GITHUB_RUN_NUMBER") ?: "local"
val appVersionCode = appVersion.split(".").map { it.toInt() }.let { (a, b, c) -> a * 10000 + b * 100 + c }

base { archivesName.set("SimpleCam-v$appVersion") } // APK: SimpleCam-v1.1.0-debug.apk

android {
    namespace = "com.silas.simplecam"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.silas.simplecam"
        minSdk = 21
        targetSdk = 34
        // versionCode vem so da versao (nao do numero do build): APK do GitHub e do PC instalam um por cima do outro
        versionCode = appVersionCode
        versionName = appVersion
        buildConfigField("String", "BUILD_NUMBER", "\"$buildNumber\"")
        buildConfigField("String", "DEFAULT_PASSWORD", "\"" + localProps.getProperty("camera.password", "").replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64") } // x86/x86_64: emuladores
    }
    signingConfigs {
        create("local") {
            // chave fixa do projeto (so para sideload, senha "android"): todo build (GitHub ou PC) sai com a mesma
            // assinatura e instala por cima do anterior sem desinstalar (desinstalar apagava o que o app aprendeu)
            storeFile = file("simplecam-debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("local")
        }
        debug { signingConfig = signingConfigs.getByName("local") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { buildConfig = true }
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    implementation(project(":shared"))
    implementation(project(":core"))
    implementation("androidx.activity:activity-compose:1.10.1")
}
