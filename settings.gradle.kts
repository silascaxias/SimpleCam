pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "SimpleCam"
include(":core")    // JVM puro: RTSP/RTP/SDP, autenticacao, G.711, varredura da rede
include(":shared")  // Kotlin Multiplatform (Android + PC): configuracao, logica de layout e telas em Compose
include(":app")     // Android (celular e TV box): decoder MediaCodec, audio, activities
include(":desktop") // PC (Windows/Linux/Mac): janela do camcanto, decoder FFmpeg
